package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import br.com.gestaocondial.autogestao.banking.GuardaDeAmbienteInter;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient.NovaRecorrencia;
import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.banking.InterRecorrencia;
import br.com.gestaocondial.autogestao.config.AlcanceDoPerfil;
import br.com.gestaocondial.autogestao.config.AlcanceDoPerfil.Alcance;
import br.com.gestaocondial.autogestao.config.EscopoDoCondominio;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Pessoa;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.dto.AutorizacaoPixAutomaticoDto;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.exception.AcessoNegadoException;
import br.com.gestaocondial.autogestao.exception.AutorizacaoPixAutomaticoNaoEncontradaException;
import br.com.gestaocondial.autogestao.exception.ContaBancariaNaoConfiguradaException;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;
import br.com.gestaocondial.autogestao.exception.UnidadeNaoEncontradaException;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.CondominioRepository;
import br.com.gestaocondial.autogestao.repository.PessoaRepository;
import br.com.gestaocondial.autogestao.repository.UnidadeRepository;
import br.com.gestaocondial.autogestao.service.PixAutomaticoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Pix Automático (Jornada 2). Sem {@code @Transactional} nos métodos de propósito: as chamadas ao
 * banco não seguram conexão do pool, e cada gravação é uma transação curta ({@link TransactionTemplate}),
 * como na sincronização de cobranças.
 *
 * <p>Regras de acesso: <b>ativar</b> só o próprio morador da unidade (é o CPF dele que vai na
 * recorrência, e o banco só aceita a autorização do titular); <b>ver e cancelar</b> o morador da
 * unidade e quem tem visão ampla (síndico, administrador). Antes de qualquer escrita no banco, a
 * {@link GuardaDeAmbienteInter} confere se a unidade está liberada.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PixAutomaticoImpl implements PixAutomaticoService {

	static final String OBJETO = "Taxa condominial";

	private static final EnumSet<SituacaoPixAutomaticoEnum> ACOMPANHADAS = EnumSet.of(SituacaoPixAutomaticoEnum.CRIADA,
			SituacaoPixAutomaticoEnum.APROVADA);

	private final AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	private final UnidadeRepository unidadeRepository;

	private final PessoaRepository pessoaRepository;

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final CondominioRepository condominioRepository;

	private final InterPixAutomaticoClient pixAutomatico;

	private final InterCobrancaClient banco;

	private final InterProperties propriedades;

	private final GuardaDeAmbienteInter guarda;

	private final AlcanceDoPerfil alcanceDoPerfil;

	private final EscopoDoCondominio escopoDoCondominio;

	private final TransactionTemplate transacao;

	static final java.time.Duration INTERVALO_MINIMO_DE_RECONSULTA = java.time.Duration.ofSeconds(10);

	/** Um pedido por unidade de cada vez: dois cliques não criam duas recorrências. */
	private final Map<Long, Object> travasPorUnidade = new ConcurrentHashMap<>();

	@Override
	public AutorizacaoPixAutomaticoDto ativar(Long idUnidade) {
		Unidade unidade = unidade(idUnidade);
		Long idCondominio = unidade.getCondominio().getId();
		escopoDoCondominio.exigirAcesso(idCondominio);
		Alcance alcance = alcanceDoPerfil.alcance();
		Pessoa devedor = moradorDaUnidade(alcance.email(), unidade)
				.orElseThrow(() -> new AcessoNegadoException(
						"Só o morador cadastrado na unidade pode ativar o Pix Automático dela."));
		String cpf = devedor.getCpf() == null ? "" : devedor.getCpf().replaceAll("\\D", "");
		if (cpf.length() != 11 || devedor.getNomeCompleto() == null || devedor.getNomeCompleto().isBlank()) {
			throw new IllegalArgumentException(
					"Seu cadastro de morador precisa de nome e CPF para ativar o Pix Automático. Fale com o síndico.");
		}

		// Trava ANTES de qualquer chamada ao banco: unidade fora da lista liberada não escreve nada.
		guarda.exigirUnidadeLiberada(unidade);
		if (!banco.integrado(idCondominio)) {
			throw new ContaBancariaNaoConfiguradaException(
					"Este condomínio ainda não tem a conta do Banco Inter configurada.");
		}

		synchronized (travasPorUnidade.computeIfAbsent(idUnidade, id -> new Object())) {
			AutorizacaoPixAutomatico vigente = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(idUnidade)
					.filter(a -> a.getSituacao().ativa())
					.orElse(null);
			if (vigente != null && vigente.getSituacao() != SituacaoPixAutomaticoEnum.PENDENTE) {
				return paraDto(vigente, alcance);
			}

			// Valor mínimo = a taxa condominial cadastrada no condomínio (decisão do dono, 2026-12-08). O dia
			// do vencimento vem do condomínio; sem ele, da última cobrança da unidade.
			Condominio condominio = condominioRepository.findById(idCondominio).orElseThrow();
			Double taxaCondominial = java.util.Optional.ofNullable(condominio.getValorTaxaCondominial())
					.filter(v -> v > 0)
					.orElseThrow(() -> new PixAutomaticoIndisponivelException(
							"O condomínio ainda não tem a taxa condominial cadastrada. Fale com o síndico."));
			LocalDate vencimentoDeReferencia = vencimentoDeReferencia(condominio, idUnidade)
					.orElseThrow(() -> new PixAutomaticoIndisponivelException(
							"O condomínio ainda não tem o dia de vencimento da taxa cadastrado. Fale com o síndico."));

			AutorizacaoPixAutomatico autorizacao = vigente != null ? vigente : new AutorizacaoPixAutomatico();
			if (vigente == null) {
				autorizacao.setUnidade(unidade);
				autorizacao.setDevedor(devedor);
				autorizacao.setContrato(contrato(unidade));
				autorizacao.setValorMinimoRecebedor(BigDecimal.valueOf(taxaCondominial).setScale(2,
						java.math.RoundingMode.HALF_UP));
				autorizacao.setDataInicial(dataInicial(vencimentoDeReferencia, LocalDate.now()));
				autorizacao.setSituacao(SituacaoPixAutomaticoEnum.PENDENTE);
			}

			// 1) location (fica registrada antes do passo seguinte: uma falha no meio é retomada, não duplicada)
			if (autorizacao.getIdLocation() == null) {
				autorizacao.setIdLocation(pixAutomatico.criarLocation(idCondominio));
			}
			autorizacao = salvar(autorizacao);

			// 2) recorrência
			String idRec = pixAutomatico.criarRecorrencia(idCondominio, new NovaRecorrencia(autorizacao.getIdLocation(),
					OBJETO + " " + rotulo(unidade), autorizacao.getContrato(), cpf, devedor.getNomeCompleto().trim(),
					autorizacao.getDataInicial(), autorizacao.getValorMinimoRecebedor()));
			autorizacao.setIdRec(idRec);
			autorizacao.setSituacao(SituacaoPixAutomaticoEnum.CRIADA);
			autorizacao = salvar(autorizacao);

			// 3) copia-e-cola: só vem no GET
			try {
				aplicar(autorizacao, pixAutomatico.consultarRecorrencia(idCondominio, idRec));
				autorizacao.setDataUltimaConsultaBanco(LocalDateTime.now());
				autorizacao = salvar(autorizacao);
			} catch (RuntimeException e) {
				log.warn("Recorrência {} criada, mas a consulta do copia-e-cola falhou; o acompanhamento busca depois.",
						idRec, e);
			}
			return paraDto(autorizacao, alcance);
		}
	}

	@Override
	public AutorizacaoPixAutomaticoDto consultar(Long idUnidade) {
		Unidade unidade = unidade(idUnidade);
		escopoDoCondominio.exigirAcesso(unidade.getCondominio().getId());
		Alcance alcance = alcanceDoPerfil.alcance();
		exigirVisao(alcance, unidade);
		AutorizacaoPixAutomatico autorizacao = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(idUnidade)
				.orElseThrow(() -> new AutorizacaoPixAutomaticoNaoEncontradaException(
						"A unidade ainda não pediu o Pix Automático."));
		return paraDto(reconsultarSeAguardandoAprovacao(autorizacao), alcance);
	}

	/**
	 * Enquanto a tela mostra o QR Code ({@code CRIADA}), a aprovação feita no app do banco aparece na hora,
	 * sem esperar o acompanhamento (a cada 30 min): a consulta reconsulta o Inter, no máximo uma vez a cada
	 * {@link #INTERVALO_MINIMO_DE_RECONSULTA} por autorização. Só leitura no banco; falha dele devolve o que
	 * está gravado.
	 */
	private AutorizacaoPixAutomatico reconsultarSeAguardandoAprovacao(AutorizacaoPixAutomatico autorizacao) {
		LocalDateTime agora = LocalDateTime.now();
		LocalDateTime ultima = autorizacao.getDataUltimaConsultaBanco();
		if (autorizacao.getSituacao() != SituacaoPixAutomaticoEnum.CRIADA || autorizacao.getIdRec() == null
				|| !propriedades.pixAutomaticoHabilitado()
				|| ultima != null && ultima.isAfter(agora.minus(INTERVALO_MINIMO_DE_RECONSULTA))) {
			return autorizacao;
		}
		try {
			SituacaoPixAutomaticoEnum antes = autorizacao.getSituacao();
			aplicar(autorizacao, pixAutomatico.consultarRecorrencia(autorizacao.getUnidade().getCondominio().getId(),
					autorizacao.getIdRec()));
			autorizacao.setDataUltimaConsultaBanco(agora);
			AutorizacaoPixAutomatico salva = salvar(autorizacao);
			if (antes != salva.getSituacao()) {
				log.info("Pix Automático da unidade {}: {} -> {} (consulta da tela)", salva.getUnidade().getId(), antes,
						salva.getSituacao());
			}
			return salva;
		} catch (RuntimeException e) {
			log.warn("Falha ao reconsultar a recorrência {}: {}", autorizacao.getIdRec(), e.getMessage());
			return autorizacao;
		}
	}

	@Override
	public AutorizacaoPixAutomaticoDto cancelar(Long idUnidade) {
		Unidade unidade = unidade(idUnidade);
		Long idCondominio = unidade.getCondominio().getId();
		escopoDoCondominio.exigirAcesso(idCondominio);
		Alcance alcance = alcanceDoPerfil.alcance();
		exigirVisao(alcance, unidade);
		AutorizacaoPixAutomatico autorizacao = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(idUnidade)
				.filter(a -> a.getSituacao().ativa())
				.orElseThrow(() -> new PixAutomaticoIndisponivelException(
						"A unidade não tem Pix Automático ativo para cancelar."));
		guarda.exigirUnidadeLiberada(unidade);

		if (autorizacao.getIdRec() == null) {
			// Nunca chegou a existir recorrência no banco (só a location): encerra localmente.
			autorizacao.setSituacao(SituacaoPixAutomaticoEnum.CANCELADA);
		} else {
			aplicar(autorizacao, pixAutomatico.cancelarRecorrencia(idCondominio, autorizacao.getIdRec()));
			if (autorizacao.getSituacao() != SituacaoPixAutomaticoEnum.CANCELADA) {
				log.warn("Inter respondeu ao cancelamento da recorrência {} com a situação {}.", autorizacao.getIdRec(),
						autorizacao.getSituacao());
			}
		}
		return paraDto(salvar(autorizacao), alcance);
	}

	@Override
	public List<AutorizacaoPixAutomaticoDto> listar(Long idCondominio) {
		Long escopo = escopoDoCondominio.restringir(idCondominio);
		if (escopo == null) {
			throw new IllegalArgumentException("Informe o condomínio.");
		}
		Alcance alcance = alcanceDoPerfil.alcance();
		// A mais recente de cada unidade (a lista vem do id mais novo para o mais antigo).
		Map<Long, AutorizacaoPixAutomatico> porUnidade = new LinkedHashMap<>();
		for (AutorizacaoPixAutomatico a : autorizacaoRepository.findByUnidadeCondominioIdOrderByIdDesc(escopo)) {
			porUnidade.putIfAbsent(a.getUnidade().getId(), a);
		}
		List<AutorizacaoPixAutomaticoDto> resultado = new ArrayList<>();
		for (AutorizacaoPixAutomatico a : porUnidade.values()) {
			if (alcance.amplo() && !alcance.apenasProprio() || alcance.unidades().contains(a.getUnidade().getId())) {
				resultado.add(paraDto(a, alcance));
			}
		}
		return resultado;
	}

	@Override
	public int acompanhar() {
		int mudancas = 0;
		for (AutorizacaoPixAutomatico autorizacao : autorizacaoRepository.findBySituacaoInAndIdRecIsNotNull(ACOMPANHADAS)) {
			Long idCondominio = autorizacao.getUnidade().getCondominio().getId();
			try {
				SituacaoPixAutomaticoEnum antes = autorizacao.getSituacao();
				aplicar(autorizacao, pixAutomatico.consultarRecorrencia(idCondominio, autorizacao.getIdRec()));
				autorizacao.setDataUltimaConsultaBanco(LocalDateTime.now());
				salvar(autorizacao);
				if (antes != autorizacao.getSituacao()) {
					mudancas++;
					log.info("Pix Automático da unidade {}: {} -> {}", autorizacao.getUnidade().getId(), antes,
							autorizacao.getSituacao());
				}
			} catch (RuntimeException e) {
				log.warn("Falha ao acompanhar a recorrência {}: {}", autorizacao.getIdRec(), e.getMessage());
			}
		}
		return mudancas;
	}

	// ------------------------------------------------------------------ regras

	/** Ex.: {@code COND1-UN1203} ou {@code COND1-BA-UN101}; no máximo 35 caracteres (limite do Inter). */
	static String contrato(Unidade unidade) {
		String bloco = unidade.getBloco() == null ? "" : unidade.getBloco().replaceAll("[^A-Za-z0-9]", "");
		String numero = unidade.getNumero().replaceAll("[^A-Za-z0-9]", "");
		String contrato = "COND" + unidade.getCondominio().getId() + (bloco.isEmpty() ? "" : "-B" + bloco) + "-UN"
				+ numero;
		return contrato.length() <= InterPixAutomaticoClient.TAMANHO_MAXIMO_DE_TEXTO ? contrato
				: contrato.substring(0, InterPixAutomaticoClient.TAMANHO_MAXIMO_DE_TEXTO);
	}

	/** Um vencimento qualquer no dia certo: o dia cadastrado no condomínio, ou o da última cobrança da unidade. */
	private java.util.Optional<LocalDate> vencimentoDeReferencia(Condominio condominio, Long idUnidade) {
		Integer dia = condominio.getDiaVencimentoTaxaOrdinaria();
		if (dia != null && dia >= 1 && dia <= 31) {
			LocalDate mes = LocalDate.now().withDayOfMonth(1);
			return java.util.Optional.of(mes.withDayOfMonth(Math.min(dia, mes.lengthOfMonth())));
		}
		return cobrancaRepository.findFirstByUnidadeIdOrderByDataVencimentoDesc(idUnidade)
				.map(CobrancaOrdinaria::getDataVencimento);
	}

	/**
	 * Primeiro vencimento coberto: o dia de vencimento da cobrança de referência, no primeiro mês
	 * que ainda dá tempo (o Bacen exige a cobrança enviada pelo menos 2 dias antes; aqui, folga de 10).
	 */
	static LocalDate dataInicial(LocalDate vencimentoDeReferencia, LocalDate hoje) {
		LocalDate data = vencimentoDeReferencia;
		while (!data.isAfter(hoje.plusDays(10))) {
			data = data.plusMonths(1);
		}
		return data;
	}

	private static String rotulo(Unidade unidade) {
		String bloco = unidade.getBloco() == null ? "" : unidade.getBloco().trim();
		return bloco.isEmpty() ? unidade.getNumero() : bloco + " " + unidade.getNumero();
	}

	private void aplicar(AutorizacaoPixAutomatico autorizacao, InterRecorrencia recorrencia) {
		SituacaoPixAutomaticoEnum situacao = SituacaoPixAutomaticoEnum.doBanco(recorrencia.status());
		if (situacao != null) {
			autorizacao.setSituacao(situacao);
		}
		if (recorrencia.pixCopiaECola() != null) {
			autorizacao.setPixCopiaECola(recorrencia.pixCopiaECola());
		}
	}

	private Unidade unidade(Long idUnidade) {
		return unidadeRepository.findById(idUnidade)
				.orElseThrow(() -> new UnidadeNaoEncontradaException("Unidade " + idUnidade + " não encontrada."));
	}

	/** O cadastro de morador de quem pede, nesta unidade (pelo e-mail do login). */
	private java.util.Optional<Pessoa> moradorDaUnidade(String email, Unidade unidade) {
		if (email == null || email.isBlank()) {
			return java.util.Optional.empty();
		}
		return pessoaRepository.findByEmailIgnoreCase(email).stream()
				.filter(p -> p.getUnidade() != null && p.getUnidade().getId().equals(unidade.getId()))
				.findFirst();
	}

	private void exigirVisao(Alcance alcance, Unidade unidade) {
		if (!alcance.podeVer(unidade.getId()) && !(alcance.amplo() && !alcance.apenasProprio())) {
			throw new AcessoNegadoException("Você só pode ver o Pix Automático da sua própria unidade.");
		}
	}

	private AutorizacaoPixAutomatico salvar(AutorizacaoPixAutomatico autorizacao) {
		return transacao.execute(status -> autorizacaoRepository.save(autorizacao));
	}

	private AutorizacaoPixAutomaticoDto paraDto(AutorizacaoPixAutomatico a, Alcance alcance) {
		boolean ativa = a.getSituacao().ativa();
		boolean podeCancelar = ativa && (alcance.amplo() || alcance.unidades().contains(a.getUnidade().getId())
				|| moradorDaUnidade(alcance.email(), a.getUnidade()).isPresent());
		String copiaECola = a.getSituacao() == SituacaoPixAutomaticoEnum.CRIADA ? a.getPixCopiaECola() : null;
		BigDecimal taxaAtual = taxaCondominialAtual(a.getUnidade());
		return new AutorizacaoPixAutomaticoDto(a.getId(), a.getUnidade().getId(), rotulo(a.getUnidade()),
				a.getSituacao(), copiaECola, a.getValorMinimoRecebedor(), a.getDataInicial(), a.getDataCadastro(),
				a.getDataAtualizacao(), podeCancelar, taxaAtual, taxaAcimaDoMinimo(a, taxaAtual));
	}

	/**
	 * Aumento da taxa depois da adesão: o mínimo gravado no banco não muda (o Bacen não deixa revisar o
	 * valor da recorrência), e a cobrança do mês já sai com o valor novo. O risco é o valor máximo que o
	 * morador pode ter definido no app do banco dele — este sinal faz a tela avisá-lo.
	 */
	static boolean taxaAcimaDoMinimo(AutorizacaoPixAutomatico a, BigDecimal taxaAtual) {
		return a.getSituacao() == SituacaoPixAutomaticoEnum.APROVADA && taxaAtual != null
				&& a.getValorMinimoRecebedor() != null && taxaAtual.compareTo(a.getValorMinimoRecebedor()) > 0;
	}

	private static BigDecimal taxaCondominialAtual(Unidade unidade) {
		Double taxa = unidade.getCondominio() == null ? null : unidade.getCondominio().getValorTaxaCondominial();
		return taxa == null || taxa <= 0 ? null
				: BigDecimal.valueOf(taxa).setScale(2, java.math.RoundingMode.HALF_UP);
	}

}
