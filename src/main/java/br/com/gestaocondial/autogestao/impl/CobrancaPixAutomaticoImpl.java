package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import br.com.gestaocondial.autogestao.banking.GuardaDeAmbienteInter;
import br.com.gestaocondial.autogestao.banking.InterApiException;
import br.com.gestaocondial.autogestao.banking.InterCobrancaRecorrente;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient.NovaCobranca;
import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.service.CobrancaPixAutomaticoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Cobrança mensal pelo Pix Automático, <b>sem boleto</b>: os boletos recorrentes do condomínio no Inter
 * deixaram de ser emitidos (última emissão em 10/12/2026), então a cobrança do mês nasce aqui.
 *
 * <ol>
 * <li><b>Gerar</b>: para cada unidade liberada com autorização {@code APROVADA}, quando o vencimento do
 * mês (dia do condomínio) entra na janela D-n até D-2, grava a cobrança da competência
 * ({@code origem PIX_AUTOMATICO}, valor = taxa do condomínio com o desconto da unidade) e, antes de
 * chamar o banco, o txid — determinístico por unidade e competência.</li>
 * <li><b>Agendar</b>: {@code PUT /pix/v2/cobr/{txid}}. Repetir o {@code PUT} com o mesmo txid nunca cria
 * uma segunda cobr.</li>
 * <li><b>Acompanhar</b>: aceite do banco do pagador ({@code ATIVA}), liquidação ({@code CONCLUIDA} →
 * paga) ou encerramento sem pagamento ({@code REJEITADA}/{@code CANCELADA}/{@code EXPIRADA} →
 * {@code NAO_PAGA}, com aviso ao morador e à gestão — não há boleto de reserva).</li>
 * </ol>
 *
 * <p>Se já existir cobrança da competência vinda de <b>boleto</b> (importada do banco), o Pix Automático
 * não gera nada naquele mês: cobrar as duas seria cobrar em dobro. Toda escrita no banco passa antes pela
 * {@link GuardaDeAmbienteInter}. Sem {@code @Transactional}: as chamadas HTTP não seguram conexão.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CobrancaPixAutomaticoImpl implements CobrancaPixAutomaticoService {

	/** O Bacen exige a cobr enviada pelo menos 2 dias antes do vencimento. */
	static final int DIAS_MINIMOS_ANTES_DO_VENCIMENTO = 2;

	private static final DateTimeFormatter MES_ANO = DateTimeFormatter.ofPattern("MM/yyyy");

	private static final int TAMANHO_MAXIMO_DA_FALHA = 200;

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	private final InterPixAutomaticoClient pixAutomatico;

	private final GuardaDeAmbienteInter guarda;

	private final InterProperties propriedades;

	private final TransactionTemplate transacao;

	private final AtomicBoolean emExecucao = new AtomicBoolean(false);

	@Override
	public int processar() {
		if (!propriedades.pixAutomaticoHabilitado()) {
			return 0;
		}
		if (!emExecucao.compareAndSet(false, true)) {
			log.info("Cobrança do Pix Automático ignorada: outra rodada já está em andamento.");
			return 0;
		}
		try {
			LocalDate hoje = LocalDate.now();
			int mudancas = 0;
			// Primeiro o que já está em andamento, depois as novas: uma cobr recém-criada só é
			// reconsultada na próxima rodada, dando tempo ao banco do pagador.
			for (Long id : idsEmAndamento()) {
				mudancas += protegido(id, () -> avancar(id, hoje));
			}
			for (Long id : gerarCobrancasDoMes(hoje)) {
				mudancas += protegido(id, () -> agendar(id, hoje));
			}
			return mudancas;
		} finally {
			emExecucao.set(false);
		}
	}

	// ------------------------------------------------------------------ gerar

	/** Grava (sem chamar o banco) as cobranças do mês que entraram na janela; devolve as que faltam agendar. */
	private List<Long> gerarCobrancasDoMes(LocalDate hoje) {
		List<Long> ids = transacao.execute(status -> {
			List<Long> lista = new ArrayList<>();
			LocalDate ate = hoje.plusDays(propriedades.diasAntesDoVencimentoPixAutomatico());
			for (AutorizacaoPixAutomatico autorizacao : autorizacaoRepository
					.findBySituacaoInAndIdRecIsNotNull(EnumSet.of(SituacaoPixAutomaticoEnum.APROVADA))) {
				Unidade unidade = autorizacao.getUnidade();
				if (!liberada(unidade) || unidade.isentaDaTaxaOrdinaria()) {
					continue;
				}
				LocalDate de = maior(hoje.plusDays(DIAS_MINIMOS_ANTES_DO_VENCIMENTO), autorizacao.getDataInicial());
				int dia = diaDeVencimento(unidade.getCondominio(), autorizacao);
				for (LocalDate vencimento : vencimentosEntre(dia, de, ate)) {
					LocalDate competencia = vencimento.withDayOfMonth(1);
					Optional<CobrancaOrdinaria> existente = cobrancaRepository
							.findByUnidadeIdAndCompetencia(unidade.getId(), competencia);
					if (existente.isPresent()) {
						CobrancaOrdinaria c = existente.get();
						if (c.getOrigemCobranca() == OrigemCobrancaEnum.PIX_AUTOMATICO
								&& c.getEtapaPixAutomatico() == null) {
							lista.add(c.getId()); // gravada numa rodada que caiu antes de agendar
						} else if (c.getOrigemCobranca() == OrigemCobrancaEnum.BOLETO) {
							log.info("Pix Automático: unidade {} já tem boleto da competência {}; nada a gerar.",
									unidade.getId(), competencia);
						}
						continue;
					}
					BigDecimal valor = valorDaTaxa(unidade);
					if (valor == null) {
						log.warn("Pix Automático: condomínio {} sem taxa condominial cadastrada; unidade {} sem cobrança.",
								unidade.getCondominio().getId(), unidade.getId());
						continue;
					}
					CobrancaOrdinaria nova = new CobrancaOrdinaria();
					nova.setUnidade(unidade);
					nova.setCompetencia(competencia);
					nova.setDataVencimento(vencimento);
					nova.setValor(valor.doubleValue());
					nova.setOrigemCobranca(OrigemCobrancaEnum.PIX_AUTOMATICO);
					nova.setAutorizacaoPixAutomatico(autorizacao);
					lista.add(cobrancaRepository.save(nova).getId());
				}
			}
			return lista;
		});
		return ids == null ? List.of() : ids;
	}

	private int agendar(Long idCobranca, LocalDate hoje) {
		Passo passo = transacao.execute(status -> {
			CobrancaOrdinaria cobranca = cobrancaRepository.findById(idCobranca).orElse(null);
			if (cobranca == null || cobranca.getEtapaPixAutomatico() != null || cobranca.getDataPagamento() != null
					|| cobranca.getAutorizacaoPixAutomatico() == null
					|| cobranca.getAutorizacaoPixAutomatico().getSituacao() != SituacaoPixAutomaticoEnum.APROVADA) {
				return null;
			}
			guarda.exigirUnidadeLiberada(cobranca.getUnidade());
			cobranca.setTxidPixAutomatico(txid(cobranca.getUnidade().getId(), cobranca.getCompetencia()));
			cobranca.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.AGENDANDO);
			cobranca.setFalhaPixAutomatico(null);
			return Passo.de(cobrancaRepository.save(cobranca));
		});
		if (passo == null) {
			return 0;
		}
		log.info("Pix Automático: agendando a cobr {} (unidade {}, competência {}).", passo.txid(),
				passo.unidade().getId(), passo.competencia());
		criarCobr(passo, hoje);
		return 1;
	}

	private void criarCobr(Passo passo, LocalDate hoje) {
		guarda.exigirUnidadeLiberada(passo.unidade());
		alterar(passo.id(), c -> c.setTentativasPixAutomatico(c.getTentativasPixAutomatico() + 1));
		InterCobrancaRecorrente resposta;
		try {
			resposta = pixAutomatico.criarCobranca(passo.idCondominio(), passo.txid(), new NovaCobranca(passo.idRec(),
					"Taxa condominial " + passo.competencia().format(MES_ANO), passo.vencimento(), passo.valor()));
		} catch (InterApiException e) {
			if (recusaDefinitiva(e)) {
				encerrar(passo.id(), EtapaPixAutomaticoEnum.FALHOU,
						"Banco recusou a cobr: " + e.getMessage() + " — combinar outra forma de pagamento.");
				log.error("Pix Automático: cobr {} recusada pelo banco; a unidade {} está sem cobrança no mês.",
						passo.txid(), passo.unidade().getId());
			} else {
				anotarFalha(passo.id(), "Falha ao criar a cobr (nova tentativa na próxima rodada): " + e.getMessage());
			}
			return;
		}
		aplicar(passo, resposta);
	}

	// ------------------------------------------------------------------ acompanhar

	private List<Long> idsEmAndamento() {
		List<Long> ids = transacao.execute(status -> cobrancaRepository
				.findByEtapaPixAutomaticoInOrderByIdAsc(EtapaPixAutomaticoEnum.EM_ANDAMENTO).stream()
				.map(CobrancaOrdinaria::getId).toList());
		return ids == null ? List.of() : ids;
	}

	private int avancar(Long idCobranca, LocalDate hoje) {
		Passo passo = transacao.execute(status -> cobrancaRepository.findById(idCobranca).map(Passo::de).orElse(null));
		if (passo == null || passo.etapa() == null || !EtapaPixAutomaticoEnum.EM_ANDAMENTO.contains(passo.etapa())) {
			return 0;
		}
		Optional<InterCobrancaRecorrente> noBanco = pixAutomatico.consultarCobranca(passo.idCondominio(), passo.txid());
		if (noBanco.isEmpty()) {
			if (passo.etapa() == EtapaPixAutomaticoEnum.AGENDANDO) {
				// O PUT anterior não chegou ao banco: tenta de novo, com o mesmo txid, enquanto houver prazo.
				if (hoje.plusDays(DIAS_MINIMOS_ANTES_DO_VENCIMENTO).isAfter(passo.vencimento())) {
					encerrar(idCobranca, EtapaPixAutomaticoEnum.FALHOU,
							"Prazo para agendar a cobr passou — combinar outra forma de pagamento.");
					log.error("Pix Automático: prazo da cobr {} passou; a unidade {} está sem cobrança no mês.",
							passo.txid(), passo.unidade().getId());
					return 1;
				}
				criarCobr(passo, hoje);
				return 1;
			}
			anotarFalha(idCobranca, "O banco não encontrou a cobr " + passo.txid() + ".");
			log.error("Pix Automático: cobr {} (etapa {}) não encontrada no banco.", passo.txid(), passo.etapa());
			return 0;
		}
		return aplicar(passo, noBanco.get()) ? 1 : 0;
	}

	/** O que a situação da cobr no banco significa para a cobrança do mês. */
	private boolean aplicar(Passo passo, InterCobrancaRecorrente cobr) {
		EtapaPixAutomaticoEnum antes = passo.etapa();
		alterar(passo.id(), c -> {
			c.setSituacaoCobr(cobr.status());
			if (cobr.concluida()) {
				marcarPaga(c);
			} else if (cobr.encerradaSemPagamento()) {
				c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.NAO_PAGA);
				c.setFalhaPixAutomatico(limitar("Cobr " + cobr.status()
						+ " sem pagamento — combinar outra forma de pagamento com o morador."));
			} else if (cobr.ativa()) {
				c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.ATIVA);
				c.setFalhaPixAutomatico(null);
			} else {
				c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE);
			}
		});
		EtapaPixAutomaticoEnum depois = etapaAtual(passo.id());
		if (depois == EtapaPixAutomaticoEnum.NAO_PAGA && antes != depois) {
			log.error("Pix Automático: cobr {} {} sem pagamento — a unidade {} ficou em aberto na competência {}.",
					passo.txid(), cobr.status(), passo.unidade().getId(), passo.competencia());
		} else if (depois == EtapaPixAutomaticoEnum.PAGA && antes != depois) {
			log.info("Pix Automático: cobr {} liquidada.", passo.txid());
		}
		return depois != antes;
	}

	// ------------------------------------------------------------------ regras

	/**
	 * Único por unidade e competência, só letras e números, 26 caracteres (o Bacen exige de 26 a 35):
	 * {@code GCPA} + unidade (15 dígitos) + {@code C} + {@code AAAAMM}.
	 */
	static String txid(Long idUnidade, LocalDate competencia) {
		return String.format("GCPA%015dC%04d%02d", idUnidade, competencia.getYear(), competencia.getMonthValue());
	}

	/** Taxa do condomínio com o desconto da unidade; nula se o condomínio não tem taxa cadastrada. */
	static BigDecimal valorDaTaxa(Unidade unidade) {
		Double taxa = unidade.getCondominio().getValorTaxaCondominial();
		if (taxa == null || taxa <= 0) {
			return null;
		}
		BigDecimal desconto = unidade.getPercentualDescontoTaxa() == null ? BigDecimal.ZERO
				: unidade.getPercentualDescontoTaxa();
		BigDecimal fator = BigDecimal.ONE.subtract(desconto.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
		return BigDecimal.valueOf(taxa).multiply(fator).setScale(2, RoundingMode.HALF_UP);
	}

	/** Dia do condomínio; sem ele, o dia do primeiro vencimento da autorização. */
	static int diaDeVencimento(Condominio condominio, AutorizacaoPixAutomatico autorizacao) {
		Integer dia = condominio.getDiaVencimentoTaxaOrdinaria();
		return dia != null && dia >= 1 && dia <= 31 ? dia : autorizacao.getDataInicial().getDayOfMonth();
	}

	/** Vencimentos (o dia, ou o último do mês quando o mês é mais curto) dentro de [de, ate]. */
	static List<LocalDate> vencimentosEntre(int dia, LocalDate de, LocalDate ate) {
		List<LocalDate> datas = new ArrayList<>();
		for (LocalDate mes = de.withDayOfMonth(1); !mes.isAfter(ate); mes = mes.plusMonths(1)) {
			LocalDate data = mes.withDayOfMonth(Math.min(dia, mes.lengthOfMonth()));
			if (!data.isBefore(de) && !data.isAfter(ate)) {
				datas.add(data);
			}
		}
		return datas;
	}

	/** 4xx que não é de autenticação nem de limite: repetir não vai mudar a resposta. */
	private static boolean recusaDefinitiva(InterApiException e) {
		Integer status = e.getStatusHttp();
		return status != null && status >= 400 && status < 500 && status != 401 && status != 403 && status != 408
				&& status != 429;
	}

	private static void marcarPaga(CobrancaOrdinaria cobranca) {
		cobranca.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.PAGA);
		if (cobranca.getDataPagamento() == null) {
			cobranca.setDataPagamento(LocalDate.now());
		}
		cobranca.setValorTotalRecebido(cobranca.getValor());
		cobranca.setOrigemRecebimento("PIX");
		cobranca.setSituacaoBanco("RECEBIDO");
		cobranca.setFalhaPixAutomatico(null);
	}

	private boolean liberada(Unidade unidade) {
		try {
			guarda.exigirUnidadeLiberada(unidade);
			return true;
		} catch (PixAutomaticoIndisponivelException e) {
			return false;
		}
	}

	private static LocalDate maior(LocalDate a, LocalDate b) {
		return b == null || a.isAfter(b) ? a : b;
	}

	// ------------------------------------------------------------------ gravação

	private int protegido(Long idCobranca, java.util.function.IntSupplier trabalho) {
		try {
			return trabalho.getAsInt();
		} catch (RuntimeException e) {
			log.warn("Pix Automático: cobrança {} não processada nesta rodada: {}", idCobranca, e.getMessage());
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

	private void encerrar(Long idCobranca, EtapaPixAutomaticoEnum etapa, String motivo) {
		alterar(idCobranca, c -> {
			c.setEtapaPixAutomatico(etapa);
			c.setFalhaPixAutomatico(limitar(motivo));
		});
	}

	private void anotarFalha(Long idCobranca, String motivo) {
		alterar(idCobranca, c -> c.setFalhaPixAutomatico(limitar(motivo)));
	}

	private EtapaPixAutomaticoEnum etapaAtual(Long idCobranca) {
		return transacao.execute(status -> cobrancaRepository.findById(idCobranca)
				.map(CobrancaOrdinaria::getEtapaPixAutomatico).orElse(null));
	}

	private static String limitar(String texto) {
		return texto == null || texto.length() <= TAMANHO_MAXIMO_DA_FALHA ? texto
				: texto.substring(0, TAMANHO_MAXIMO_DA_FALHA);
	}

	/** Retrato do que cada passo precisa, lido numa transação curta e usado fora dela. */
	private record Passo(Long id, Long idCondominio, Unidade unidade, String txid, String idRec,
			LocalDate competencia, LocalDate vencimento, BigDecimal valor, EtapaPixAutomaticoEnum etapa) {

		static Passo de(CobrancaOrdinaria c) {
			AutorizacaoPixAutomatico autorizacao = c.getAutorizacaoPixAutomatico();
			return new Passo(c.getId(), c.getUnidade().getCondominio().getId(), c.getUnidade(),
					c.getTxidPixAutomatico(), autorizacao == null ? null : autorizacao.getIdRec(), c.getCompetencia(),
					c.getDataVencimento(), c.getValor() == null ? null : BigDecimal.valueOf(c.getValor()),
					c.getEtapaPixAutomatico());
		}
	}

}
