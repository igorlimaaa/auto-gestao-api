package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
import br.com.gestaocondial.autogestao.domain.TaxaExtra;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.TaxaExtraRepository;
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
 * ({@code origem PIX_AUTOMATICO}, valor = taxa do condomínio com o desconto da unidade + parcelas das
 * taxas extras da competência) e, antes de chamar o banco, o txid — determinístico por unidade e
 * competência.</li>
 * <li><b>Agendar</b>: {@code PUT /pix/v2/cobr/{txid}}. Repetir o {@code PUT} com o mesmo txid nunca cria
 * uma segunda cobr.</li>
 * <li><b>Acompanhar</b>: aceite do banco do pagador ({@code ATIVA}), liquidação ({@code CONCLUIDA} →
 * paga) ou encerramento sem pagamento ({@code REJEITADA}/{@code CANCELADA}/{@code EXPIRADA} →
 * {@code NAO_PAGA}, com aviso ao morador e à gestão — não há boleto de reserva).</li>
 * <li><b>Retentar</b>: débito recusado com a cobr ainda {@code ATIVA} (falta de saldo ou limite — os
 * códigos que encerram a cobr não voltam) ganha nova tentativa no dia seguinte, até 3, em datas
 * distintas, até 7 dias corridos depois do vencimento original (política {@code PERMITE_3R_7D}).</li>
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

	/** Política {@code PERMITE_3R_7D}: até 3 retentativas... */
	static final int MAXIMO_DE_RETENTATIVAS = 3;

	/** ...até 7 dias corridos depois do vencimento original. */
	static final int DIAS_PARA_RETENTAR = 7;

	/**
	 * Códigos de rejeição da tentativa que, pelo Bacen, encerram a própria cobr ({@code CobRTentativas}):
	 * retentar não adianta. Recusa por qualquer outro código com a cobr ainda {@code ATIVA} (falta de saldo
	 * ou de limite) é retentada.
	 */
	static final Set<String> CODIGOS_QUE_ENCERRAM_A_COBR = Set.of("AC05", "AM09", "CRNC", "DENC", "DTED", "FCD2",
			"GRER", "MIDI", "MSUC", "NITX", "UDEI");

	private static final String RECUSOU_A_RETENTATIVA = "o banco recusou a retentativa";

	private static final DateTimeFormatter DIA_MES = DateTimeFormatter.ofPattern("dd/MM");

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	private final TaxaExtraRepository taxaExtraRepository;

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
				if (!liberada(unidade)) {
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
					// Isenta não paga a taxa ordinária, mas paga as taxas extras do mês.
					BigDecimal taxa = unidade.isentaDaTaxaOrdinaria() ? BigDecimal.ZERO : valorDaTaxa(unidade);
					if (taxa == null) {
						log.warn("Pix Automático: condomínio {} sem taxa condominial cadastrada; unidade {} sem cobrança.",
								unidade.getCondominio().getId(), unidade.getId());
						continue;
					}
					CobrancaOrdinaria nova = new CobrancaOrdinaria();
					nova.setUnidade(unidade);
					nova.setCompetencia(competencia);
					nova.setDataVencimento(vencimento);
					BigDecimal extras = taxasExtrasDaCompetencia(unidade.getCondominio(), competencia);
					if (taxa.add(extras).signum() <= 0) {
						continue; // isenta sem taxa extra no mês: nada a cobrar
					}
					nova.setValor(taxa.add(extras).doubleValue());
					nova.setValorTaxasExtrasPixAutomatico(extras.signum() > 0 ? extras.doubleValue() : null);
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
					infoAdicional(passo), passo.vencimento(), passo.valor()));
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
		boolean mudou = aplicar(passo, noBanco.get());
		boolean retentou = noBanco.get().ativa() && retentarSePreciso(passo, noBanco.get(), hoje);
		return mudou || retentou ? 1 : 0;
	}

	/**
	 * Débito recusado com a cobr ainda {@code ATIVA}: pede nova tentativa para o dia seguinte, se ainda
	 * couber na política (3 retentativas, datas distintas, até 7 dias corridos do vencimento original).
	 */
	private boolean retentarSePreciso(Passo passo, InterCobrancaRecorrente cobr, LocalDate hoje) {
		if (cobr.temTentativaEmAberto()) {
			return false;
		}
		InterCobrancaRecorrente.Tentativa ultima = cobr.ultimaTentativa().orElse(null);
		if (ultima == null || !ultima.rejeitada()) {
			return false;
		}
		String codigo = ultima.codigoDeRejeicao();
		if (codigo != null && CODIGOS_QUE_ENCERRAM_A_COBR.contains(codigo)) {
			return false; // o banco encerra a cobr; a próxima consulta a leva a NAO_PAGA
		}
		Retentativas feitas = transacao.execute(status -> cobrancaRepository.findById(passo.id())
				.map(c -> new Retentativas(c.getRetentativasPixAutomatico(), c.getDataUltimaRetentativaPixAutomatico(),
						c.getFalhaPixAutomatico()))
				.orElse(null));
		if (feitas == null) {
			return false;
		}
		String recusa = "Débito recusado" + (codigo == null ? "" : " (" + codigo + ")");
		LocalDate data = proximaRetentativa(hoje, passo.vencimento(), ultima.data(), feitas.quantidade(),
				feitas.ultima());
		if (data == null) {
			if (feitas.falha() != null && feitas.falha().contains(RECUSOU_A_RETENTATIVA)) {
				return false; // mantém o motivo que o banco deu
			}
			anotarFalha(passo.id(), recusa + "; sem nova tentativa (limite de 3 ou de 7 dias do vencimento) "
					+ "— combinar o pagamento com o morador.");
			return false;
		}
		guarda.exigirUnidadeLiberada(passo.unidade());
		try {
			pixAutomatico.solicitarRetentativa(passo.idCondominio(), passo.txid(), data);
		} catch (InterApiException e) {
			if (recusaDefinitiva(e)) {
				// O banco não aceita (política sem retentativa, data fora da janela...): não insistir a cada hora.
				alterar(passo.id(), c -> {
					c.setRetentativasPixAutomatico(MAXIMO_DE_RETENTATIVAS);
					c.setFalhaPixAutomatico(limitar(recusa + "; " + RECUSOU_A_RETENTATIVA + ": " + e.getMessage()
							+ " — combinar o pagamento com o morador."));
				});
				log.error("Pix Automático: retentativa da cobr {} recusada pelo banco.", passo.txid());
			} else {
				anotarFalha(passo.id(), recusa + "; falha ao pedir a retentativa (nova chance na próxima rodada): "
						+ e.getMessage());
			}
			return false;
		}
		int numero = feitas.quantidade() + 1;
		alterar(passo.id(), c -> {
			c.setRetentativasPixAutomatico(numero);
			c.setDataUltimaRetentativaPixAutomatico(data);
			c.setFalhaPixAutomatico(limitar(recusa + "; nova tentativa em " + data.format(DIA_MES) + " (" + numero
					+ "/" + MAXIMO_DE_RETENTATIVAS + ")."));
		});
		log.warn("Pix Automático: débito da cobr {} recusado ({}); retentativa {}/{} pedida para {}.", passo.txid(),
				codigo, numero, MAXIMO_DE_RETENTATIVAS, data);
		return true;
	}

	/**
	 * Data da próxima retentativa, ou nula se a política não permite mais: amanhã (o Bacen exige data
	 * futura), depois da tentativa recusada e da última retentativa pedida (datas distintas), no máximo
	 * 3 retentativas e até 7 dias corridos depois do vencimento original.
	 */
	static LocalDate proximaRetentativa(LocalDate hoje, LocalDate vencimento, LocalDate dataDaRecusada,
			int retentativasFeitas, LocalDate ultimaRetentativa) {
		if (retentativasFeitas >= MAXIMO_DE_RETENTATIVAS || vencimento == null) {
			return null;
		}
		LocalDate data = hoje.plusDays(1);
		if (dataDaRecusada != null && !data.isAfter(dataDaRecusada)) {
			data = dataDaRecusada.plusDays(1);
		}
		if (ultimaRetentativa != null && !data.isAfter(ultimaRetentativa)) {
			data = ultimaRetentativa.plusDays(1);
		}
		return data.isAfter(vencimento.plusDays(DIAS_PARA_RETENTAR)) ? null : data;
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
				if (c.getEtapaPixAutomatico() != EtapaPixAutomaticoEnum.ATIVA) {
					c.setFalhaPixAutomatico(null); // a nota de recusa/retentativa fica enquanto segue ATIVA
				}
				c.setEtapaPixAutomatico(EtapaPixAutomaticoEnum.ATIVA);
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

	/**
	 * Soma das parcelas de taxas extras do condomínio que caem na competência (vale para toda unidade, sem o
	 * desconto da taxa ordinária). Cada taxa extra é o valor por unidade, dividido em {@code numeroParcelas}
	 * parcelas (sem parcelas = parcela única) cobradas em meses seguidos a partir do mês seguinte ao do
	 * cadastro; a última parcela absorve o arredondamento. Condomínio sem {@code possuiTaxaExtra} não soma
	 * nada.
	 */
	BigDecimal taxasExtrasDaCompetencia(Condominio condominio, LocalDate competencia) {
		if (!Boolean.TRUE.equals(condominio.getPossuiTaxaExtra())) {
			return BigDecimal.ZERO;
		}
		return taxaExtraRepository.findAllByCondominioId(condominio.getId()).stream()
				.map(taxa -> parcelaNaCompetencia(taxa, competencia)).reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	static BigDecimal parcelaNaCompetencia(TaxaExtra taxa, LocalDate competencia) {
		if (taxa.getValorTaxaExtra() == null || taxa.getValorTaxaExtra() <= 0 || taxa.getDataCadastro() == null) {
			return BigDecimal.ZERO;
		}
		int parcelas = taxa.getNumeroParcelas() == null || taxa.getNumeroParcelas() < 1 ? 1 : taxa.getNumeroParcelas();
		LocalDate primeira = mesDoCadastro(taxa.getDataCadastro()).plusMonths(1);
		long indice = ChronoUnit.MONTHS.between(primeira, competencia.withDayOfMonth(1));
		if (indice < 0 || indice >= parcelas) {
			return BigDecimal.ZERO;
		}
		BigDecimal total = BigDecimal.valueOf(taxa.getValorTaxaExtra()).setScale(2, RoundingMode.HALF_UP);
		BigDecimal parcela = total.divide(BigDecimal.valueOf(parcelas), 2, RoundingMode.HALF_UP);
		return indice == parcelas - 1 ? total.subtract(parcela.multiply(BigDecimal.valueOf(parcelas - 1L))) : parcela;
	}

	private static LocalDate mesDoCadastro(Date data) {
		LocalDate dia = data instanceof java.sql.Date sql ? sql.toLocalDate()
				: data.toInstant().atZone(ZoneId.of("America/Sao_Paulo")).toLocalDate();
		return dia.withDayOfMonth(1);
	}

	private static String infoAdicional(Passo passo) {
		String texto = "Taxa condominial " + passo.competencia().format(MES_ANO);
		if (passo.taxasExtras().signum() <= 0) {
			return texto;
		}
		return passo.valor() != null && passo.valor().compareTo(passo.taxasExtras()) == 0
				? "Taxa extra " + passo.competencia().format(MES_ANO) : texto + " + taxa extra";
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
			LocalDate competencia, LocalDate vencimento, BigDecimal valor, EtapaPixAutomaticoEnum etapa,
			BigDecimal taxasExtras) {

		static Passo de(CobrancaOrdinaria c) {
			AutorizacaoPixAutomatico autorizacao = c.getAutorizacaoPixAutomatico();
			return new Passo(c.getId(), c.getUnidade().getCondominio().getId(), c.getUnidade(),
					c.getTxidPixAutomatico(), autorizacao == null ? null : autorizacao.getIdRec(), c.getCompetencia(),
					c.getDataVencimento(), c.getValor() == null ? null : BigDecimal.valueOf(c.getValor()),
					c.getEtapaPixAutomatico(),
					c.getValorTaxasExtrasPixAutomatico() == null ? BigDecimal.ZERO
							: BigDecimal.valueOf(c.getValorTaxasExtrasPixAutomatico()));
		}
	}

	private record Retentativas(int quantidade, LocalDate ultima, String falha) {
	}

}
