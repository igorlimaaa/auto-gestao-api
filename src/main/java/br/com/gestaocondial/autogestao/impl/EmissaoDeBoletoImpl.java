package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import br.com.gestaocondial.autogestao.banking.GuardaDeAmbienteInter;
import br.com.gestaocondial.autogestao.banking.InterApiException;
import br.com.gestaocondial.autogestao.banking.InterCobranca;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.Mensagem;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.Mora;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.Multa;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.NovoBoleto;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.Pagador;
import br.com.gestaocondial.autogestao.banking.InterCobrancaRecorrente;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.banking.SituacoesDoBanco;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Endereco;
import br.com.gestaocondial.autogestao.domain.Pessoa;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.enumeration.EtapaBoletoEnum;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.CondominioRepository;
import br.com.gestaocondial.autogestao.repository.PessoaRepository;
import br.com.gestaocondial.autogestao.repository.UnidadeRepository;
import br.com.gestaocondial.autogestao.service.EmissaoDeBoletoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * O sistema emite os boletos do mês ({@code POST /cobranca/v3/cobrancas}) — o internet banking deixou de
 * emitir por causa do limite de boletos do Inter. Três passos por rodada:
 *
 * <ol>
 * <li><b>Pix não pago</b>: cobrança do Pix Automático sem pagamento depois da hora-limite (16h, Brasília) do
 * dia do vencimento — ou que já falhou/foi recusada antes disso. Confere a cobr no banco logo antes (paga:
 * nada a emitir), cancela a cobr se o banco ainda deixar e emite o boleto com o mesmo vencimento (ou hoje,
 * se o vencimento já passou), com a multa e os juros do condomínio. A cobrança vira
 * {@code origem BOLETO}, etapa do Pix {@code SUBSTITUIDA_POR_BOLETO}.</li>
 * <li><b>Retomar</b> as emissões interrompidas ({@code EMITINDO}).</li>
 * <li><b>D-15</b>: unidade sem Pix Automático que cubra o mês recebe o boleto 15 dias antes do vencimento.</li>
 * </ol>
 *
 * <p>O {@code POST} não é idempotente: o estado ({@code EMITINDO} + {@code seuNumero}) é gravado antes, e toda
 * emissão primeiro procura na listagem do banco um boleto com o mesmo {@code seuNumero} e vencimento — se a
 * rodada anterior caiu depois de o banco emitir, o boleto é aproveitado em vez de emitido de novo. Toda escrita
 * passa antes pela {@link GuardaDeAmbienteInter}. Sem {@code @Transactional} em volta das chamadas HTTP.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmissaoDeBoletoImpl implements EmissaoDeBoletoService {

	/** Etapas do Pix em que o mês ainda não foi pago nem passou para o boleto. */
	static final Set<EtapaPixAutomaticoEnum> PIX_SEM_PAGAMENTO = Set.of(EtapaPixAutomaticoEnum.AGENDANDO,
			EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, EtapaPixAutomaticoEnum.ATIVA, EtapaPixAutomaticoEnum.FALHOU,
			EtapaPixAutomaticoEnum.NAO_PAGA);

	private static final Set<EtapaPixAutomaticoEnum> PIX_JA_SEM_CHANCE = Set.of(EtapaPixAutomaticoEnum.FALHOU,
			EtapaPixAutomaticoEnum.NAO_PAGA);

	/** Limite do Inter para {@code seuNumero}. */
	static final int TAMANHO_MAXIMO_SEU_NUMERO = 15;

	private static final DateTimeFormatter MES_ANO = DateTimeFormatter.ofPattern("MM/yyyy");

	private static final DateTimeFormatter MES_ANO_CURTO = DateTimeFormatter.ofPattern("MMyy");

	private static final DateTimeFormatter ANO_CURTO = DateTimeFormatter.ofPattern("yy");

	private static final int TAMANHO_MAXIMO_DA_FALHA = 200;

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	private final CondominioRepository condominioRepository;

	private final UnidadeRepository unidadeRepository;

	private final PessoaRepository pessoaRepository;

	private final InterCobrancaClient banco;

	private final InterPixAutomaticoClient pixAutomatico;

	private final GuardaDeAmbienteInter guarda;

	private final InterProperties propriedades;

	private final ValorDaCobrancaMensal valores;

	private final TransactionTemplate transacao;

	private final AtomicBoolean emExecucao = new AtomicBoolean(false);

	@Override
	public int processar() {
		return processar(LocalDateTime.now(ValorDaCobrancaMensal.BRASILIA));
	}

	/** Uma rodada no instante dado (horário de Brasília). */
	int processar(LocalDateTime agora) {
		if (!propriedades.emissaoDeBoletoHabilitada()) {
			return 0;
		}
		if (!emExecucao.compareAndSet(false, true)) {
			log.info("Emissão de boletos ignorada: outra rodada já está em andamento.");
			return 0;
		}
		try {
			LocalDate hoje = agora.toLocalDate();
			Set<Long> feitas = new HashSet<>();
			int mudancas = 0;
			for (Long id : pixSemPagamentoVencido(agora)) {
				feitas.add(id);
				mudancas += protegido(id, () -> substituirPorBoleto(id, hoje));
			}
			for (Long id : idsEmitindo()) {
				if (feitas.add(id)) {
					mudancas += protegido(id, () -> emitir(id, hoje));
				}
			}
			for (Long id : gerarBoletosDoMes(hoje)) {
				if (feitas.add(id)) {
					mudancas += protegido(id, () -> emitir(id, hoje));
				}
			}
			return mudancas;
		} finally {
			emExecucao.set(false);
		}
	}

	// ------------------------------------------------------------------ Pix não pago → boleto

	private List<Long> pixSemPagamentoVencido(LocalDateTime agora) {
		List<Long> ids = transacao.execute(status -> cobrancaRepository
				.findByOrigemCobrancaAndEtapaPixAutomaticoInAndDataPagamentoIsNullOrderByIdAsc(
						OrigemCobrancaEnum.PIX_AUTOMATICO, PIX_SEM_PAGAMENTO)
				.stream()
				.filter(c -> devidaAoBoleto(c.getEtapaPixAutomatico(), c.getDataVencimento(), agora,
						propriedades.emissaoBoleto().horaLimitePix()))
				.filter(c -> guarda.emissaoDeBoletoLiberada(c.getUnidade()))
				.map(CobrancaOrdinaria::getId).toList());
		return ids == null ? List.of() : ids;
	}

	/**
	 * Já falhou ou foi recusada: boleto agora. Senão, só depois da hora-limite do dia do vencimento (ou com o
	 * vencimento já passado).
	 */
	static boolean devidaAoBoleto(EtapaPixAutomaticoEnum etapa, LocalDate vencimento, LocalDateTime agora,
			java.time.LocalTime horaLimite) {
		if (PIX_JA_SEM_CHANCE.contains(etapa)) {
			return true;
		}
		if (vencimento == null) {
			return false;
		}
		LocalDate hoje = agora.toLocalDate();
		return vencimento.isBefore(hoje) || vencimento.isEqual(hoje) && !agora.toLocalTime().isBefore(horaLimite);
	}

	private int substituirPorBoleto(Long idCobranca, LocalDate hoje) {
		PixDoMes pix = transacao.execute(status -> cobrancaRepository.findById(idCobranca)
				.filter(c -> c.getOrigemCobranca() == OrigemCobrancaEnum.PIX_AUTOMATICO && c.getDataPagamento() == null)
				.map(c -> new PixDoMes(c.getUnidade().getCondominio().getId(), c.getUnidade(), c.getTxidPixAutomatico(),
						c.getDataVencimento()))
				.orElse(null));
		if (pix == null) {
			return 0;
		}
		guarda.exigirEmissaoDeBoletoLiberada(pix.unidade());
		String situacaoCobr = null;
		if (pix.txid() != null) {
			// Conferido logo antes de emitir: com a cobr paga, boleto seria cobrança em dobro. Se a consulta
			// falhar, nada é emitido nesta rodada.
			Optional<InterCobrancaRecorrente> cobr = pixAutomatico.consultarCobranca(pix.idCondominio(), pix.txid());
			if (cobr.isPresent() && cobr.get().concluida()) {
				alterar(idCobranca, c -> {
					c.setSituacaoCobr(cobr.get().status());
					CobrancaPixAutomaticoImpl.marcarPaga(c);
				});
				log.info("Emissão de boletos: cobr {} já liquidada; nada a emitir.", pix.txid());
				return 1;
			}
			situacaoCobr = cobr.map(InterCobrancaRecorrente::status).orElse(null);
			if (cobr.isPresent() && cobr.get().cancelavel()) {
				try {
					situacaoCobr = pixAutomatico.cancelarCobranca(pix.idCondominio(), pix.txid()).status();
				} catch (RuntimeException e) {
					// Já no dia da liquidação o banco pode não deixar cancelar. O boleto sai assim mesmo; se a
					// cobr liquidar depois, o Pix Automático cancela o boleto (vigilância).
					log.warn("Emissão de boletos: cobr {} não cancelada ({}); emitindo o boleto assim mesmo.",
							pix.txid(), e.getMessage());
				}
			}
		}
		String situacaoFinal = situacaoCobr;
		LocalDate vencimentoDoBoleto = pix.vencimento() == null || pix.vencimento().isBefore(hoje) ? hoje
				: pix.vencimento();
		Boolean trocada = transacao.execute(status -> cobrancaRepository.findById(idCobranca)
				.filter(c -> c.getOrigemCobranca() == OrigemCobrancaEnum.PIX_AUTOMATICO && c.getDataPagamento() == null)
				.map(c -> {
					if (situacaoFinal != null) {
						c.setSituacaoCobr(situacaoFinal);
					}
					c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.SUBSTITUIDA_POR_BOLETO);
					c.setFalhaPixAutomatico("Pix não pago até o vencimento — o mês passou a ser cobrado por boleto.");
					c.setOrigemCobranca(OrigemCobrancaEnum.BOLETO);
					c.setDataVencimento(vencimentoDoBoleto);
					c.setSeuNumero(seuNumero(c.getUnidade(), c.getCompetencia()));
					c.setEtapaBoleto(EtapaBoletoEnum.EMITINDO);
					c.setFalhaBoleto(null);
					cobrancaRepository.save(c);
					return true;
				}).orElse(false));
		if (!Boolean.TRUE.equals(trocada)) {
			return 0;
		}
		log.warn("Emissão de boletos: Pix da unidade {} não pago até o vencimento; emitindo o boleto.",
				pix.unidade().getId());
		emitir(idCobranca, hoje);
		return 1;
	}

	// ------------------------------------------------------------------ D-15

	private List<Long> idsEmitindo() {
		List<Long> ids = transacao.execute(status -> cobrancaRepository
				.findByEtapaBoletoOrderByIdAsc(EtapaBoletoEnum.EMITINDO).stream().map(CobrancaOrdinaria::getId)
				.toList());
		return ids == null ? List.of() : ids;
	}

	/** Grava (sem chamar o banco) os boletos que entraram na janela de D-15; devolve os que faltam emitir. */
	private List<Long> gerarBoletosDoMes(LocalDate hoje) {
		List<Long> ids = transacao.execute(status -> {
			List<Long> lista = new ArrayList<>();
			LocalDate ate = hoje.plusDays(Math.max(1, propriedades.emissaoBoleto().diasAntesDoVencimento()));
			for (Condominio condominio : condominioRepository.findAll()) {
				Integer dia = condominio.getDiaVencimentoTaxaOrdinaria();
				if (dia == null || dia < 1 || dia > 31 || !banco.integrado(condominio.getId())) {
					continue;
				}
				for (Unidade unidade : unidadeRepository.findByCondominioIdAndAtivaTrue(condominio.getId())) {
					if (!guarda.emissaoDeBoletoLiberada(unidade)) {
						continue;
					}
					for (LocalDate vencimento : CobrancaPixAutomaticoImpl.vencimentosEntre(dia, hoje, ate)) {
						Long id = gerar(unidade, vencimento, hoje);
						if (id != null) {
							lista.add(id);
						}
					}
				}
			}
			return lista;
		});
		return ids == null ? List.of() : ids;
	}

	private Long gerar(Unidade unidade, LocalDate vencimento, LocalDate hoje) {
		LocalDate competencia = vencimento.withDayOfMonth(1);
		if (cobrancaRepository.findByUnidadeIdAndCompetencia(unidade.getId(), competencia).isPresent()) {
			return null; // já cobrada: boleto (importado ou emitido) ou cobr do Pix
		}
		if (cobertaPeloPix(unidade, vencimento, hoje)) {
			return null; // a cobr do Pix Automático sai entre D-7 e D-2
		}
		ValorDaCobrancaMensal.Composicao valor = valores.calcular(unidade, competencia);
		if (valor == null) {
			log.warn("Emissão de boletos: condomínio {} sem taxa condominial cadastrada; unidade {} sem boleto.",
					unidade.getCondominio().getId(), unidade.getId());
			return null;
		}
		if (valor.total().signum() <= 0) {
			return null; // isenta sem taxa extra no mês
		}
		DadosDoPagador pagador = pagador(unidade);
		if (pagador.motivo() != null) {
			log.warn("Emissão de boletos: unidade {} sem boleto da competência {}: {}", unidade.getId(), competencia,
					pagador.motivo());
			return null;
		}
		CobrancaOrdinaria nova = new CobrancaOrdinaria();
		nova.setUnidade(unidade);
		nova.setCompetencia(competencia);
		nova.setDataVencimento(vencimento);
		nova.setValor(valor.total().doubleValue());
		nova.setValorTaxasExtras(valor.temTaxasExtras() ? valor.taxasExtras().doubleValue() : null);
		nova.setOrigemCobranca(OrigemCobrancaEnum.BOLETO);
		nova.setSeuNumero(seuNumero(unidade, competencia));
		nova.setEtapaBoleto(EtapaBoletoEnum.EMITINDO);
		return cobrancaRepository.save(nova).getId();
	}

	/**
	 * O mês vai ser cobrado pela cobr do Pix Automático? Autorização aprovada que já vale no vencimento, Pix
	 * ligado para a unidade e ainda dentro do prazo de agendar a cobr (D-2). Fora disso, boleto.
	 */
	private boolean cobertaPeloPix(Unidade unidade, LocalDate vencimento, LocalDate hoje) {
		if (!propriedades.pixAutomaticoHabilitado()
				|| vencimento.isBefore(hoje.plusDays(CobrancaPixAutomaticoImpl.DIAS_MINIMOS_ANTES_DO_VENCIMENTO))) {
			return false;
		}
		try {
			guarda.exigirUnidadeLiberada(unidade);
		} catch (PixAutomaticoIndisponivelException e) {
			return false;
		}
		return autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade.getId())
				.filter(a -> a.getSituacao() == SituacaoPixAutomaticoEnum.APROVADA && a.getIdRec() != null)
				.filter(a -> a.getDataInicial() == null || !a.getDataInicial().isAfter(vencimento))
				.isPresent();
	}

	// ------------------------------------------------------------------ emitir

	private int emitir(Long idCobranca, LocalDate hoje) {
		Emissao emissao = transacao.execute(status -> {
			CobrancaOrdinaria c = cobrancaRepository.findById(idCobranca).orElse(null);
			if (c == null || c.getEtapaBoleto() != EtapaBoletoEnum.EMITINDO) {
				return null;
			}
			if (c.getCodigoSolicitacao() != null) {
				// A importação dos boletos já achou o emitido numa rodada que caiu antes de gravar.
				c.setEtapaBoleto(EtapaBoletoEnum.EMITIDO);
				c.setFalhaBoleto(null);
				cobrancaRepository.save(c);
				return null;
			}
			return montar(c);
		});
		if (emissao == null) {
			return 0;
		}
		guarda.exigirEmissaoDeBoletoLiberada(emissao.unidade());
		if (emissao.motivo() != null) {
			encerrar(idCobranca, emissao.motivo());
			log.error("Emissão de boletos: unidade {} ficou sem boleto da competência {}: {}",
					emissao.unidade().getId(), emissao.competencia(), emissao.motivo());
			return 1;
		}
		String codigo = jaEmitido(emissao);
		if (codigo == null) {
			try {
				codigo = banco.emitir(emissao.idCondominio(), emissao.boleto());
			} catch (InterApiException e) {
				if (CobrancaPixAutomaticoImpl.recusaDefinitiva(e)) {
					encerrar(idCobranca, "Banco recusou o boleto: " + e.getMessage());
					log.error("Emissão de boletos: banco recusou o boleto {} (unidade {}); a unidade está sem boleto "
							+ "no mês.", emissao.boleto().seuNumero(), emissao.unidade().getId());
					return 1;
				}
				alterar(idCobranca, c -> c.setFalhaBoleto(
						limitar("Falha ao emitir (nova tentativa na próxima rodada): " + e.getMessage())));
				return 0;
			}
		}
		InterCobranca detalhe;
		try {
			detalhe = banco.recuperar(emissao.idCondominio(), codigo);
		} catch (RuntimeException e) {
			detalhe = null; // linha digitável e Pix chegam pela importação seguinte
		}
		String codigoFinal = codigo;
		InterCobranca detalheFinal = detalhe;
		alterar(idCobranca, c -> {
			c.setCodigoSolicitacao(codigoFinal);
			c.setEtapaBoleto(EtapaBoletoEnum.EMITIDO);
			c.setFalhaBoleto(null);
			c.setDataEmissao(hoje);
			if (detalheFinal != null) {
				completar(c, detalheFinal);
			}
		});
		log.info("Emissão de boletos: boleto {} emitido (unidade {}, competência {}).", emissao.boleto().seuNumero(),
				emissao.unidade().getId(), emissao.competencia());
		return 1;
	}

	/**
	 * Boleto que o banco já tem para a unidade no mesmo vencimento: o deste sistema ({@code seuNumero} igual,
	 * emitido numa rodada que caiu no meio) ou o do internet banking ({@code <número>-<AA>}, o padrão da
	 * recorrência antiga) que a importação ainda não trouxe (ou deixou como pendência). Nos dois casos não se
	 * emite outro: a cobrança passa a apontar para o que existe.
	 */
	private String jaEmitido(Emissao emissao) {
		LocalDate vencimento = LocalDate.parse(emissao.boleto().dataVencimento());
		String legado = seuNumeroDoInternetBanking(emissao.unidade(), vencimento);
		return banco.listar(emissao.idCondominio(), vencimento, vencimento).stream()
				.map(InterCobranca::cobranca)
				.filter(c -> c != null && c.codigoSolicitacao() != null
						&& (emissao.boleto().seuNumero().equals(c.seuNumero()) || legado.equals(c.seuNumero()))
						&& !SituacoesDoBanco.cancelada(c.situacao()))
				.map(InterCobranca.Cobranca::codigoSolicitacao)
				.findFirst().orElse(null);
	}

	private Emissao montar(CobrancaOrdinaria c) {
		Unidade unidade = c.getUnidade();
		Condominio condominio = unidade.getCondominio();
		if (c.getSeuNumero() == null || c.getSeuNumero().length() > TAMANHO_MAXIMO_SEU_NUMERO) {
			return Emissao.recusada(unidade, c.getCompetencia(),
					"Número da unidade longo demais para o seuNumero do boleto (" + c.getSeuNumero() + ").");
		}
		DadosDoPagador pagador = pagador(unidade);
		if (pagador.motivo() != null) {
			return Emissao.recusada(unidade, c.getCompetencia(), pagador.motivo());
		}
		BigDecimal valor = BigDecimal.valueOf(c.getValor()).setScale(2, RoundingMode.HALF_UP);
		BigDecimal extras = c.getValorTaxasExtras() == null ? BigDecimal.ZERO
				: BigDecimal.valueOf(c.getValorTaxasExtras()).setScale(2, RoundingMode.HALF_UP);
		String descricao = new ValorDaCobrancaMensal.Composicao(valor.subtract(extras), extras)
				.descricao(c.getCompetencia().format(MES_ANO));
		NovoBoleto boleto = new NovoBoleto(c.getSeuNumero(), valor, c.getDataVencimento().toString(),
				propriedades.emissaoBoleto().diasAgenda(), pagador.pagador(), multa(condominio), mora(condominio),
				new Mensagem(descricao, rotulo(unidade)));
		return new Emissao(condominio.getId(), unidade, c.getCompetencia(), boleto, null);
	}

	/** Multa do condomínio (% sobre o valor); sem multa cadastrada, o boleto vai sem. */
	static Multa multa(Condominio condominio) {
		Double multa = condominio.getValorMulta();
		return multa == null || multa <= 0 ? null
				: new Multa("PERCENTUAL", BigDecimal.valueOf(multa).setScale(2, RoundingMode.HALF_UP), null);
	}

	/** Juros do condomínio, como taxa mensal (%); sem juros cadastrados, o boleto vai sem. */
	static Mora mora(Condominio condominio) {
		Double juros = condominio.getValorJuros();
		return juros == null || juros <= 0 ? null
				: new Mora("TAXAMENSAL", BigDecimal.valueOf(juros).setScale(2, RoundingMode.HALF_UP), null);
	}

	/**
	 * {@code <número da unidade>-<MMAA>} (ex. {@code 1203-0127}): único por unidade e mês, e no mesmo formato
	 * "número-ano" que a importação dos boletos entende (o último trecho de 4 dígitos).
	 */
	/** O {@code seuNumero} dos boletos da recorrência do internet banking: {@code <número>-<AA>}. */
	static String seuNumeroDoInternetBanking(Unidade unidade, LocalDate vencimento) {
		return unidade.getNumero().trim() + "-" + vencimento.format(ANO_CURTO);
	}

	static String seuNumero(Unidade unidade, LocalDate competencia) {
		return unidade.getNumero().trim() + "-" + competencia.format(MES_ANO_CURTO);
	}

	/**
	 * Quem paga: o devedor do Pix Automático, se for morador da unidade; senão o primeiro morador cadastrado
	 * nela com CPF/CNPJ. Endereço: sempre o do <b>cadastro do condomínio</b> (rua, bairro, cidade, UF, CEP),
	 * com a unidade no complemento — o endereço próprio do morador não é usado. O Inter exige rua, cidade, UF
	 * e CEP.
	 */
	private DadosDoPagador pagador(Unidade unidade) {
		List<Pessoa> moradores = pessoaRepository.findByUnidadeIdOrderByIdAsc(unidade.getId());
		Long idDevedor = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade.getId())
				.map(AutorizacaoPixAutomatico::getDevedor).map(Pessoa::getId).orElse(null);
		Pessoa pessoa = moradores.stream().filter(p -> p.getId().equals(idDevedor) && documento(p) != null).findFirst()
				.orElseGet(() -> moradores.stream().filter(p -> documento(p) != null).findFirst().orElse(null));
		if (pessoa == null) {
			return DadosDoPagador.sem("Nenhum morador com CPF cadastrado na unidade.");
		}
		Endereco endereco = unidade.getCondominio().getEndereco();
		if (!completo(endereco)) {
			return DadosDoPagador.sem("Endereço do condomínio sem rua, CEP, cidade ou UF — complete o cadastro.");
		}
		String documento = documento(pessoa);
		String complemento = rotulo(unidade)
				+ (endereco.getComplemento() == null ? "" : " " + endereco.getComplemento());
		return new DadosDoPagador(new Pagador(documento, documento.length() == 11 ? "FISICA" : "JURIDICA",
				cortar(pessoa.getNomeCompleto(), 100), cortar(endereco.getEndereco(), 90), null,
				cortar(complemento, 30), cortar(endereco.getBairro(), 60), cortar(endereco.getCidade(), 60),
				endereco.getUf().trim().toUpperCase(), String.format("%08d", endereco.getCep()),
				cortar(pessoa.getEmail(), 50)), null);
	}

	private static String documento(Pessoa pessoa) {
		if (pessoa.getCpf() == null || pessoa.getNomeCompleto() == null || pessoa.getNomeCompleto().isBlank()) {
			return null;
		}
		String digitos = pessoa.getCpf().replaceAll("\\D", "");
		return digitos.length() == 11 || digitos.length() == 14 ? digitos : null;
	}

	private static boolean completo(Endereco endereco) {
		return endereco != null && endereco.getCep() != null && endereco.getEndereco() != null
				&& !endereco.getEndereco().isBlank() && endereco.getCidade() != null && !endereco.getCidade().isBlank()
				&& endereco.getUf() != null && endereco.getUf().trim().length() == 2;
	}

	private static String rotulo(Unidade unidade) {
		String bloco = unidade.getBloco() == null || unidade.getBloco().isBlank() ? ""
				: " Bloco " + unidade.getBloco().trim();
		return "Unidade " + unidade.getNumero().trim() + bloco;
	}

	/** Já vinculada: os dados do boleto chegam do detalhe do banco. */
	private static void completar(CobrancaOrdinaria c, InterCobranca detalhe) {
		if (detalhe.cobranca() != null) {
			c.setSituacaoBanco(detalhe.cobranca().situacao());
		}
		if (detalhe.boleto() != null) {
			c.setNossoNumero(detalhe.boleto().nossoNumero());
			c.setLinhaDigitavel(detalhe.boleto().linhaDigitavel());
			c.setCodigoBarras(detalhe.boleto().codigoBarras());
		}
		if (detalhe.pix() != null) {
			c.setTxid(detalhe.pix().txid());
			c.setPixCopiaCola(detalhe.pix().pixCopiaECola());
		}
	}

	// ------------------------------------------------------------------ gravação

	private int protegido(Long idCobranca, IntSupplier trabalho) {
		try {
			return trabalho.getAsInt();
		} catch (RuntimeException e) {
			log.warn("Emissão de boletos: cobrança {} não processada nesta rodada: {}", idCobranca, e.getMessage());
			return 0;
		}
	}

	private void alterar(Long idCobranca, Consumer<CobrancaOrdinaria> mudanca) {
		transacao.executeWithoutResult(status -> {
			CobrancaOrdinaria cobranca = cobrancaRepository.findById(idCobranca).orElseThrow();
			mudanca.accept(cobranca);
			cobrancaRepository.save(cobranca);
		});
	}

	private void encerrar(Long idCobranca, String motivo) {
		alterar(idCobranca, c -> {
			c.setEtapaBoleto(EtapaBoletoEnum.FALHOU);
			c.setFalhaBoleto(limitar(motivo));
		});
	}

	private static String limitar(String texto) {
		return cortar(texto, TAMANHO_MAXIMO_DA_FALHA);
	}

	private static String cortar(String texto, int tamanho) {
		if (texto == null) {
			return null;
		}
		String limpo = texto.trim();
		return limpo.length() <= tamanho ? limpo : limpo.substring(0, tamanho);
	}

	private record PixDoMes(Long idCondominio, Unidade unidade, String txid, LocalDate vencimento) {
	}

	private record DadosDoPagador(Pagador pagador, String motivo) {

		static DadosDoPagador sem(String motivo) {
			return new DadosDoPagador(null, motivo);
		}
	}

	private record Emissao(Long idCondominio, Unidade unidade, LocalDate competencia, NovoBoleto boleto,
			String motivo) {

		static Emissao recusada(Unidade unidade, LocalDate competencia, String motivo) {
			return new Emissao(null, unidade, competencia, null, motivo);
		}
	}

}
