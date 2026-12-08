package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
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
import br.com.gestaocondial.autogestao.banking.InterCobranca;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient;
import br.com.gestaocondial.autogestao.banking.InterCobrancaRecorrente;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient.NovaCobranca;
import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.banking.SituacoesDoBanco;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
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
 * Troca o boleto do mês pela cobr do Pix Automático, um passo por vez, com cada passo gravado antes
 * da chamada seguinte ao banco — uma queda no meio é retomada na próxima rodada, nunca repetida às
 * cegas. A regra que guia a ordem: a unidade nunca fica sem cobrança nem com duas.
 *
 * <ol>
 * <li><b>Agendar</b>: entre D-n e D-2 do vencimento, grava o txid (determinístico por unidade e
 * competência) e faz o {@code PUT /pix/v2/cobr/{txid}} com o valor e o vencimento do boleto.</li>
 * <li><b>Aceite</b>: espera o banco do pagador aceitar (cobr {@code ATIVA}). Se não aceitar até a
 * véspera do vencimento, a cobr é cancelada e o boleto continua valendo.</li>
 * <li><b>Cancelar o boleto</b>: só com a cobr aceita, e conferindo antes que o boleto não foi pago.
 * Se o boleto não puder ser cancelado até a véspera, a cobr é que é cancelada.</li>
 * <li><b>Acompanhar</b>: a cobr liquidada marca a cobrança como paga.</li>
 * </ol>
 *
 * <p>Toda escrita no banco passa antes pela {@link GuardaDeAmbienteInter} (fora do sandbox, só as
 * unidades liberadas). Sem {@code @Transactional}: as chamadas HTTP não seguram conexão do pool.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CobrancaPixAutomaticoImpl implements CobrancaPixAutomaticoService {

	/** O Bacen exige a cobr enviada pelo menos 2 dias antes do vencimento. */
	static final int DIAS_MINIMOS_ANTES_DO_VENCIMENTO = 2;

	static final String MOTIVO_CANCELAMENTO_BOLETO = "Substituido por cobranca via Pix Automatico";

	private static final DateTimeFormatter MES_ANO = DateTimeFormatter.ofPattern("MM/yyyy");

	private static final int TAMANHO_MAXIMO_DA_FALHA = 200;

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	private final InterPixAutomaticoClient pixAutomatico;

	private final InterCobrancaClient banco;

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
			for (Candidata candidata : candidatas(hoje)) {
				mudancas += protegido(candidata.idCobranca(), () -> agendar(candidata, hoje));
			}
			return mudancas;
		} finally {
			emExecucao.set(false);
		}
	}

	// ------------------------------------------------------------------ agendar

	private List<Candidata> candidatas(LocalDate hoje) {
		List<Candidata> candidatas = transacao.execute(status -> {
			List<Candidata> lista = new ArrayList<>();
			LocalDate ate = hoje.plusDays(propriedades.diasAntesDoVencimentoPixAutomatico());
			for (AutorizacaoPixAutomatico autorizacao : autorizacaoRepository
					.findBySituacaoInAndIdRecIsNotNull(EnumSet.of(SituacaoPixAutomaticoEnum.APROVADA))) {
				if (!liberada(autorizacao.getUnidade())) {
					continue;
				}
				LocalDate de = maior(hoje.plusDays(DIAS_MINIMOS_ANTES_DO_VENCIMENTO), autorizacao.getDataInicial());
				if (de.isAfter(ate)) {
					continue;
				}
				cobrancaRepository.findCandidatasAoPixAutomatico(autorizacao.getUnidade().getId(), de, ate,
						SituacoesDoBanco.FINAIS)
						.forEach(c -> lista.add(new Candidata(c.getId(), autorizacao.getId())));
			}
			return lista;
		});
		return candidatas == null ? List.of() : candidatas;
	}

	private int agendar(Candidata candidata, LocalDate hoje) {
		Passo passo = transacao.execute(status -> {
			CobrancaOrdinaria cobranca = cobrancaRepository.findById(candidata.idCobranca()).orElse(null);
			AutorizacaoPixAutomatico autorizacao = autorizacaoRepository.findById(candidata.idAutorizacao())
					.orElse(null);
			if (cobranca == null || autorizacao == null || cobranca.getEtapaPixAutomatico() != null
					|| cobranca.getDataPagamento() != null
					|| autorizacao.getSituacao() != SituacaoPixAutomaticoEnum.APROVADA) {
				return null;
			}
			guarda.exigirUnidadeLiberada(cobranca.getUnidade());
			cobranca.setAutorizacaoPixAutomatico(autorizacao);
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
				encerrar(passo.id(), EtapaPixAutomaticoEnum.FALHOU, "Banco recusou a cobr: " + e.getMessage());
				log.warn("Pix Automático: cobr {} recusada pelo banco; o boleto continua valendo.", passo.txid());
			} else {
				anotarFalha(passo.id(), "Falha ao criar a cobr (nova tentativa na próxima rodada): " + e.getMessage());
			}
			return;
		}
		aplicar(passo.comEtapa(EtapaPixAutomaticoEnum.AGENDANDO), resposta, hoje);
	}

	// ------------------------------------------------------------------ avançar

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
		Optional<InterCobrancaRecorrente> naBanco = pixAutomatico.consultarCobranca(passo.idCondominio(), passo.txid());
		if (naBanco.isEmpty()) {
			if (passo.etapa() == EtapaPixAutomaticoEnum.AGENDANDO) {
				// O PUT anterior não chegou ao banco: tenta de novo enquanto houver prazo.
				if (hoje.plusDays(DIAS_MINIMOS_ANTES_DO_VENCIMENTO).isAfter(passo.vencimento())) {
					encerrar(idCobranca, EtapaPixAutomaticoEnum.FALHOU, "Prazo para agendar a cobr passou.");
					return 1;
				}
				criarCobr(passo, hoje);
				return 1;
			}
			anotarFalha(idCobranca, "O banco não encontrou a cobr " + passo.txid() + ".");
			log.error("Pix Automático: cobr {} (etapa {}) não encontrada no banco.", passo.txid(), passo.etapa());
			return 0;
		}
		return aplicar(passo, naBanco.get(), hoje) ? 1 : 0;
	}

	/** O coração da troca: o que fazer com a situação da cobr, conforme a etapa em que estamos. */
	private boolean aplicar(Passo passo, InterCobrancaRecorrente cobr, LocalDate hoje) {
		EtapaPixAutomaticoEnum antes = passo.etapa();
		alterar(passo.id(), c -> c.setSituacaoCobr(cobr.status()));
		switch (antes) {
			case AGENDANDO, AGUARDANDO_ACEITE -> {
				if (cobr.encerradaSemPagamento()) {
					encerrar(passo.id(), EtapaPixAutomaticoEnum.FALHOU, "Cobr " + cobr.status() + " antes da troca.");
				} else if (passo.boletoPago()) {
					desfazer(passo, cobr, "Boleto pago antes do aceite da cobr.");
				} else if (cobr.ativa() || cobr.concluida()) {
					alterar(passo.id(), c -> c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.CANCELANDO_BOLETO));
					trocarBoleto(passo.comEtapa(EtapaPixAutomaticoEnum.CANCELANDO_BOLETO), cobr, hoje);
				} else {
					alterar(passo.id(), c -> c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE));
					if (ultimoDia(passo, hoje)) {
						desfazer(passo, cobr, "Cobr não aceita pelo banco do pagador até a véspera do vencimento.");
					}
				}
			}
			case CANCELANDO_BOLETO -> trocarBoleto(passo, cobr, hoje);
			case ATIVA -> {
				if (cobr.concluida()) {
					alterar(passo.id(), c -> marcarPaga(c));
					log.info("Pix Automático: cobr {} liquidada.", passo.txid());
				} else if (cobr.encerradaSemPagamento()) {
					encerrar(passo.id(), EtapaPixAutomaticoEnum.NAO_PAGA, "Cobr " + cobr.status()
							+ " depois do cancelamento do boleto: emitir novo boleto para a unidade.");
					log.error("Pix Automático: cobr {} {} sem pagamento e o boleto já foi cancelado — a unidade {} "
							+ "precisa de um novo boleto.", passo.txid(), cobr.status(), passo.unidade().getId());
				}
			}
			default -> {
				return false;
			}
		}
		return etapaAtual(passo.id()) != antes;
	}

	/**
	 * Com a cobr aceita, cancela o boleto. Antes, confere no banco: boleto pago desfaz a cobr; boleto
	 * já cancelado (cancelamento anterior que não chegou a ser gravado aqui) só conclui a troca.
	 */
	private void trocarBoleto(Passo passo, InterCobrancaRecorrente cobr, LocalDate hoje) {
		String situacaoDoBoleto;
		try {
			situacaoDoBoleto = situacaoDoBoleto(passo);
		} catch (InterApiException e) {
			anotarFalha(passo.id(), "Falha ao consultar o boleto: " + e.getMessage());
			return;
		}
		if (SituacoesDoBanco.cancelada(situacaoDoBoleto)) {
			converter(passo, cobr);
			return;
		}
		if (SituacoesDoBanco.paga(situacaoDoBoleto)) {
			if (cobr.concluida()) {
				anotarFalha(passo.id(), "ATENÇÃO: boleto e cobr pagos — devolver um dos pagamentos.");
				log.error("Pix Automático: boleto e cobr {} pagos na mesma competência.", passo.txid());
				return;
			}
			desfazer(passo, cobr, "Boleto pago antes do cancelamento.");
			return;
		}
		if (cobr.encerradaSemPagamento()) {
			encerrar(passo.id(), EtapaPixAutomaticoEnum.FALHOU, "Cobr " + cobr.status() + " antes da troca.");
			return;
		}
		try {
			guarda.exigirUnidadeLiberada(passo.unidade());
			pixAutomatico.cancelarBoleto(passo.idCondominio(), passo.codigoSolicitacao(), MOTIVO_CANCELAMENTO_BOLETO);
		} catch (InterApiException e) {
			anotarFalha(passo.id(), "Falha ao cancelar o boleto: " + e.getMessage());
			if (ultimoDia(passo, hoje)) {
				// A falha pode ter sido só na resposta: confere de novo antes de desfazer a cobr.
				String depois = situacaoDoBoletoOuNulo(passo);
				if (SituacoesDoBanco.cancelada(depois)) {
					converter(passo, cobr);
				} else if (depois != null) {
					desfazer(passo, cobr, "Boleto não pôde ser cancelado até a véspera do vencimento.");
				}
			}
			return;
		}
		converter(passo, cobr);
	}

	/** Boleto cancelado: a cobrança do mês passa a ser a cobr. */
	private void converter(Passo passo, InterCobrancaRecorrente cobr) {
		alterar(passo.id(), c -> {
			c.setOrigemCobranca(OrigemCobrancaEnum.PIX_AUTOMATICO);
			c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.ATIVA);
			c.setFalhaPixAutomatico(null);
			if (cobr.concluida()) {
				marcarPaga(c);
			}
		});
		log.info("Pix Automático: boleto {} cancelado; a competência {} da unidade {} segue pela cobr {}.",
				passo.codigoSolicitacao(), passo.competencia(), passo.unidade().getId(), passo.txid());
	}

	/** Cancela a cobr e deixa o boleto valendo. Se o cancelamento falhar, tenta de novo na próxima rodada. */
	private void desfazer(Passo passo, InterCobrancaRecorrente cobr, String motivo) {
		if (cobr.cancelavel()) {
			try {
				guarda.exigirUnidadeLiberada(passo.unidade());
				InterCobrancaRecorrente cancelada = pixAutomatico.cancelarCobranca(passo.idCondominio(), passo.txid());
				alterar(passo.id(), c -> c.setSituacaoCobr(cancelada.status()));
			} catch (InterApiException e) {
				anotarFalha(passo.id(), "ATENÇÃO: cobr não cancelada (" + e.getMessage() + "). " + motivo);
				log.error("Pix Automático: não foi possível cancelar a cobr {} ({}): {}", passo.txid(), motivo,
						e.getMessage());
				return;
			}
		}
		encerrar(passo.id(), EtapaPixAutomaticoEnum.DESFEITA, motivo);
		log.warn("Pix Automático: cobr {} desfeita — {} O boleto continua valendo.", passo.txid(), motivo);
	}

	// ------------------------------------------------------------------ regras

	/**
	 * Único por unidade e competência, só letras e números, 26 caracteres (o Bacen exige de 26 a 35):
	 * {@code GCPA} + unidade (15 dígitos) + {@code C} + {@code AAAAMM}. Repetir o {@code PUT} com ele
	 * nunca cria uma segunda cobr para o mesmo mês.
	 */
	static String txid(Long idUnidade, LocalDate competencia) {
		return String.format("GCPA%015dC%04d%02d", idUnidade, competencia.getYear(), competencia.getMonthValue());
	}

	/** Véspera do vencimento ou depois: último momento para cancelar a cobr com segurança. */
	private static boolean ultimoDia(Passo passo, LocalDate hoje) {
		return !hoje.isBefore(passo.vencimento().minusDays(1));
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
	}

	private boolean liberada(Unidade unidade) {
		try {
			guarda.exigirUnidadeLiberada(unidade);
			return true;
		} catch (PixAutomaticoIndisponivelException e) {
			return false;
		}
	}

	private String situacaoDoBoleto(Passo passo) {
		InterCobranca boleto = banco.recuperar(passo.idCondominio(), passo.codigoSolicitacao());
		if (boleto == null || boleto.cobranca() == null) {
			throw new InterApiException("O Banco Inter não devolveu o boleto " + passo.codigoSolicitacao() + ".");
		}
		return boleto.cobranca().situacao();
	}

	private String situacaoDoBoletoOuNulo(Passo passo) {
		try {
			return situacaoDoBoleto(passo);
		} catch (InterApiException e) {
			return null;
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

	private record Candidata(Long idCobranca, Long idAutorizacao) {
	}

	/** Retrato do que cada passo precisa, lido numa transação curta e usado fora dela. */
	private record Passo(Long id, Long idCondominio, Unidade unidade, String txid, String idRec,
			String codigoSolicitacao, LocalDate competencia, LocalDate vencimento, BigDecimal valor,
			EtapaPixAutomaticoEnum etapa, boolean boletoPago) {

		static Passo de(CobrancaOrdinaria c) {
			AutorizacaoPixAutomatico autorizacao = c.getAutorizacaoPixAutomatico();
			return new Passo(c.getId(), c.getUnidade().getCondominio().getId(), c.getUnidade(),
					c.getTxidPixAutomatico(), autorizacao == null ? null : autorizacao.getIdRec(),
					c.getCodigoSolicitacao(), c.getCompetencia(), c.getDataVencimento(),
					c.getValor() == null ? null : BigDecimal.valueOf(c.getValor()), c.getEtapaPixAutomatico(),
					c.getDataPagamento() != null || SituacoesDoBanco.paga(c.getSituacaoBanco()));
		}

		Passo comEtapa(EtapaPixAutomaticoEnum nova) {
			return new Passo(id, idCondominio, unidade, txid, idRec, codigoSolicitacao, competencia, vencimento, valor,
					nova, boletoPago);
		}
	}

}
