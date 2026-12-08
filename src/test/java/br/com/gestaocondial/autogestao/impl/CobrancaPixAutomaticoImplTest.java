package br.com.gestaocondial.autogestao.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import br.com.gestaocondial.autogestao.banking.InterApiException;
import br.com.gestaocondial.autogestao.banking.InterCobranca;
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient;
import br.com.gestaocondial.autogestao.banking.InterCobrancaRecorrente;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient.NovaCobranca;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Endereco;
import br.com.gestaocondial.autogestao.domain.Pessoa;
import br.com.gestaocondial.autogestao.domain.TaxaExtra;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.dto.CobrancaOrdinariaDto;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.MotivoDePendenciaEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaBancoPendenteRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.CondominioRepository;
import br.com.gestaocondial.autogestao.repository.EnderecoRepository;
import br.com.gestaocondial.autogestao.repository.PessoaRepository;
import br.com.gestaocondial.autogestao.repository.TaxaExtraRepository;
import br.com.gestaocondial.autogestao.repository.UnidadeRepository;
import br.com.gestaocondial.autogestao.service.CobrancaOrdinariaService;
import br.com.gestaocondial.autogestao.service.CobrancaPixAutomaticoService;
import br.com.gestaocondial.autogestao.service.SincronizacaoBancariaService;

/**
 * Cobrança mensal pelo Pix Automático, sem boleto, com o banco SIMULADO — nenhuma chamada real ao
 * Inter. Configurado como produção com só a unidade 101 liberada. Taxa do condomínio 850, vencimento no
 * dia de daqui a 5 dias (dentro da janela D-7 a D-2).
 */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@TestPropertySource(properties = { "banking.inter.pix-automatico.habilitado=true",
		"banking.inter.url-base=https://cdpj.partners.bancointer.com.br",
		"banking.inter.pix-automatico.unidades-liberadas=101",
		"banking.inter.pix-automatico.dias-antes-do-vencimento=7" })
class CobrancaPixAutomaticoImplTest {

	private static final String ID_REC = "RR1234567890123456789012345AB";

	@Autowired
	private CobrancaPixAutomaticoService servico;

	@Autowired
	private SincronizacaoBancariaService sincronizacao;

	@Autowired
	private CobrancaOrdinariaService cobrancas;

	@Autowired
	private AutorizacaoPixAutomaticoRepository autorizacaoRepository;

	@Autowired
	private CobrancaOrdinariaRepository cobrancaRepository;

	@Autowired
	private CobrancaBancoPendenteRepository pendenciaRepository;

	@Autowired
	private CondominioRepository condominioRepository;

	@Autowired
	private EnderecoRepository enderecoRepository;

	@Autowired
	private PessoaRepository pessoaRepository;

	@Autowired
	private UnidadeRepository unidadeRepository;

	@Autowired
	private TaxaExtraRepository taxaExtraRepository;

	@MockitoBean
	private InterCobrancaClient banco;

	@MockitoBean
	private InterPixAutomaticoClient pix;

	private Condominio condominio;

	private Unidade unidade101;

	private Unidade unidade102;

	private LocalDate vencimento;

	@BeforeEach
	void prepararCenario() {
		vencimento = LocalDate.now().plusDays(5);
		condominio = new Condominio();
		condominio.setEndereco(enderecoRepository.save(new Endereco()));
		condominio.setPossuiTaxaExtra(false);
		condominio.setValorTaxaCondominial(850.0);
		condominio.setDiaVencimentoTaxaOrdinaria(vencimento.getDayOfMonth());
		condominio = condominioRepository.save(condominio);
		unidade101 = unidade("101");
		unidade102 = unidade("102");
		when(banco.integrado(any())).thenReturn(true);
	}

	@AfterEach
	void limparDados() {
		pendenciaRepository.deleteAll();
		cobrancaRepository.deleteAll();
		autorizacaoRepository.deleteAll();
		pessoaRepository.deleteAll();
		unidadeRepository.deleteAll();
		taxaExtraRepository.deleteAll();
		condominioRepository.deleteAll();
		enderecoRepository.deleteAll();
	}

	@Test
	void geraACobrancaDoMesSemBoletoEAcompanhaAtePaga() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		String txid = CobrancaPixAutomaticoImpl.txid(unidade101.getId(), vencimento.withDayOfMonth(1));
		when(pix.criarCobranca(anyLong(), eq(txid), any())).thenReturn(cobr(txid, "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), eq(txid), enviada.capture());
		assertEquals(ID_REC, enviada.getValue().idRec());
		assertEquals(vencimento, enviada.getValue().dataDeVencimento());
		assertEquals(0, new BigDecimal("850.00").compareTo(enviada.getValue().valor()));
		CobrancaOrdinaria gerada = unica();
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, gerada.getOrigemCobranca());
		assertEquals(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, gerada.getEtapaPixAutomatico());
		assertEquals(vencimento.withDayOfMonth(1), gerada.getCompetencia());
		assertNull(gerada.getCodigoSolicitacao());

		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "ATIVA")));
		servico.processar();
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, unica().getEtapaPixAutomatico());

		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "CONCLUIDA")));
		servico.processar();
		CobrancaOrdinaria paga = unica();
		assertEquals(EtapaPixAutomaticoEnum.PAGA, paga.getEtapaPixAutomatico());
		assertNotNull(paga.getDataPagamento());
		assertEquals("PIX", paga.getOrigemRecebimento());

		// Nunca uma segunda cobr nem uma segunda cobrança da mesma competência.
		verify(pix, times(1)).criarCobranca(anyLong(), anyString(), any());
		assertEquals(1, cobrancaRepository.count());
	}

	@Test
	void descontoDaUnidadeEntraNoValor() {
		unidade101.setPercentualDescontoTaxa(new BigDecimal("50"));
		unidade101 = unidadeRepository.save(unidade101);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), anyString(), enviada.capture());
		assertEquals(0, new BigDecimal("425.00").compareTo(enviada.getValue().valor()));
	}

	@Test
	void unidadeIsentaSemTaxaExtraNaoECobrada() {
		unidade101.setPercentualDescontoTaxa(new BigDecimal("100"));
		unidade101 = unidadeRepository.save(unidade101);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void vencimentoAlemDeD7AindaNaoGeraNada() {
		condominio.setDiaVencimentoTaxaOrdinaria(LocalDate.now().plusDays(9).getDayOfMonth());
		condominioRepository.save(condominio);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void vencimentoAMenosDeDoisDiasNaoGeraNada() {
		condominio.setDiaVencimentoTaxaOrdinaria(LocalDate.now().plusDays(1).getDayOfMonth());
		condominioRepository.save(condominio);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
	}

	@Test
	void unidadeForaDaListaLiberadaNaoGeraNada() {
		autorizacao(unidade102, SituacaoPixAutomaticoEnum.APROVADA);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void autorizacaoAindaNaoAprovadaNaoGeraNada() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.CRIADA);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
	}

	@Test
	void competenciaQueJaTemBoletoNaoECobradaEmDobro() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = new CobrancaOrdinaria();
		boleto.setUnidade(unidade101);
		boleto.setCompetencia(vencimento.withDayOfMonth(1));
		boleto.setDataVencimento(vencimento);
		boleto.setCodigoSolicitacao("cod-101");
		boleto.setValor(850.0);
		cobrancaRepository.save(boleto);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
		assertEquals(1, cobrancaRepository.count());
	}

	@Test
	void recusaDefinitivaNaCriacaoMarcaFalhou() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenThrow(new InterApiException("HTTP 400", null, 400));

		servico.processar();

		CobrancaOrdinaria falhou = unica();
		assertEquals(EtapaPixAutomaticoEnum.FALHOU, falhou.getEtapaPixAutomatico());
		assertNotNull(falhou.getFalhaPixAutomatico());
	}

	@Test
	void falhaTemporariaRetomaComOMesmoTxid() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		String txid = CobrancaPixAutomaticoImpl.txid(unidade101.getId(), vencimento.withDayOfMonth(1));
		when(pix.criarCobranca(anyLong(), eq(txid), any()))
				.thenThrow(new InterApiException("HTTP 503", null, 503))
				.thenReturn(cobr(txid, "CRIADA"));

		servico.processar();
		assertEquals(EtapaPixAutomaticoEnum.AGENDANDO, unica().getEtapaPixAutomatico());

		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.empty());
		servico.processar();

		verify(pix, times(2)).criarCobranca(anyLong(), eq(txid), any());
		CobrancaOrdinaria depois = unica();
		assertEquals(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, depois.getEtapaPixAutomatico());
		assertEquals(2, depois.getTentativasPixAutomatico());
		assertEquals(1, cobrancaRepository.count());
	}

	@Test
	void cobrRecusadaFicaNaoPaga() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		String txid = CobrancaPixAutomaticoImpl.txid(unidade101.getId(), vencimento.withDayOfMonth(1));
		when(pix.criarCobranca(anyLong(), eq(txid), any())).thenReturn(cobr(txid, "ATIVA"));
		servico.processar();

		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "REJEITADA")));
		servico.processar();

		CobrancaOrdinaria naoPaga = unica();
		assertEquals(EtapaPixAutomaticoEnum.NAO_PAGA, naoPaga.getEtapaPixAutomatico());
		assertNull(naoPaga.getDataPagamento());
	}

	@Test
	void boletoImportadoDeUmMesJaCobradoPeloPixViraPendenciaEnaoSobrescreve() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));
		servico.processar();
		when(banco.listar(anyLong(), any(), any())).thenReturn(List.of(new InterCobranca(
				new InterCobranca.Cobranca("cod-novo", "101-" + vencimento.getYear() % 100, "A_RECEBER", null, null,
						vencimento, new BigDecimal("850.00"), null, null),
				null, null)));

		sincronizacao.importar(condominio.getId());

		CobrancaOrdinaria doPix = unica();
		assertNull(doPix.getCodigoSolicitacao());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, doPix.getOrigemCobranca());
		assertEquals(MotivoDePendenciaEnum.COMPETENCIA_DUPLICADA,
				pendenciaRepository.findAll().get(0).getMotivo());
	}

	@Test
	void telaNaoOfereceBoletoParaCobrancaDoPix() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "ATIVA"));
		servico.processar();

		CobrancaOrdinariaDto dto = cobrancas.findCobranca(unica().getId());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, dto.getOrigemCobranca());
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, dto.getEtapaPixAutomatico());
		assertEquals(Boolean.FALSE, dto.getPodeVerBoleto());
	}

	// ------------------------------------------------------------------ taxas extras

	@Test
	void parcelaDaTaxaExtraDaCompetenciaEntraNaCobr() {
		condominio.setPossuiTaxaExtra(true);
		condominio = condominioRepository.save(condominio);
		LocalDate competencia = vencimento.withDayOfMonth(1);
		taxaExtra(new BigDecimal("300"), 3, competencia.minusMonths(1)); // 1ª de 3 parcelas de 100
		taxaExtra(new BigDecimal("50"), null, competencia.minusMonths(1)); // parcela única
		taxaExtra(new BigDecimal("999"), 1, competencia.minusMonths(2)); // já cobrada no mês passado
		taxaExtra(new BigDecimal("777"), 2, competencia); // começa no mês seguinte
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), anyString(), enviada.capture());
		assertEquals(0, new BigDecimal("1000.00").compareTo(enviada.getValue().valor()), "850 + 100 + 50");
		assertTrue(enviada.getValue().infoAdicional().endsWith("+ taxa extra"));
		CobrancaOrdinaria gerada = unica();
		assertEquals(1000.0, gerada.getValor());
		assertEquals(150.0, gerada.getValorTaxasExtrasPixAutomatico());
	}

	@Test
	void descontoDaUnidadeNaoAlcancaATaxaExtra() {
		condominio.setPossuiTaxaExtra(true);
		condominio = condominioRepository.save(condominio);
		taxaExtra(new BigDecimal("200"), 2, vencimento.withDayOfMonth(1).minusMonths(1));
		unidade101.setPercentualDescontoTaxa(new BigDecimal("50"));
		unidade101 = unidadeRepository.save(unidade101);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), anyString(), enviada.capture());
		assertEquals(0, new BigDecimal("525.00").compareTo(enviada.getValue().valor()), "425 + 100");
	}

	@Test
	void unidadeIsentaPagaSoATaxaExtraDoMes() {
		condominio.setPossuiTaxaExtra(true);
		condominio = condominioRepository.save(condominio);
		taxaExtra(new BigDecimal("300"), 3, vencimento.withDayOfMonth(1).minusMonths(1));
		unidade101.setPercentualDescontoTaxa(new BigDecimal("100"));
		unidade101 = unidadeRepository.save(unidade101);
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), anyString(), enviada.capture());
		assertEquals(0, new BigDecimal("100.00").compareTo(enviada.getValue().valor()));
		assertTrue(enviada.getValue().infoAdicional().startsWith("Taxa extra "), enviada.getValue().infoAdicional());
		assertEquals(100.0, unica().getValorTaxasExtrasPixAutomatico());
	}

	@Test
	void condominioSemTaxaExtraMarcadaNaoSomaNada() {
		taxaExtra(new BigDecimal("300"), 3, vencimento.withDayOfMonth(1).minusMonths(1));
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "CRIADA"));

		servico.processar();

		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), anyString(), enviada.capture());
		assertEquals(0, new BigDecimal("850.00").compareTo(enviada.getValue().valor()));
		assertEquals("Taxa condominial " + vencimento.format(java.time.format.DateTimeFormatter.ofPattern("MM/yyyy")),
				enviada.getValue().infoAdicional());
		assertNull(unica().getValorTaxasExtrasPixAutomatico());
	}

	@Test
	void ultimaParcelaAbsorveOArredondamento() {
		TaxaExtra taxa = new TaxaExtra();
		taxa.setValorTaxaExtra(100.0);
		taxa.setNumeroParcelas(3);
		taxa.setDataCadastro(data(LocalDate.of(2026, 12, 20)));
		assertEquals(new BigDecimal("33.33"), CobrancaPixAutomaticoImpl.parcelaNaCompetencia(taxa, LocalDate.of(2027, 1, 1)));
		assertEquals(new BigDecimal("33.33"), CobrancaPixAutomaticoImpl.parcelaNaCompetencia(taxa, LocalDate.of(2027, 2, 1)));
		assertEquals(new BigDecimal("33.34"), CobrancaPixAutomaticoImpl.parcelaNaCompetencia(taxa, LocalDate.of(2027, 3, 1)));
		assertEquals(0, BigDecimal.ZERO.compareTo(CobrancaPixAutomaticoImpl.parcelaNaCompetencia(taxa, LocalDate.of(2027, 4, 1))));
		assertEquals(0, BigDecimal.ZERO.compareTo(CobrancaPixAutomaticoImpl.parcelaNaCompetencia(taxa, LocalDate.of(2026, 12, 1))));
	}

	// ------------------------------------------------------------------ retentativa

	@Test
	void debitoRecusadoPorSaldoGanhaRetentativaNoDiaSeguinte() {
		String txid = cobrAtiva();
		LocalDate hoje = LocalDate.now();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobrComTentativas(txid,
				tentativa(hoje.minusDays(1), "REJEITADA", "AM04"))));

		servico.processar();

		verify(pix).solicitarRetentativa(anyLong(), eq(txid), eq(hoje.plusDays(1)));
		CobrancaOrdinaria cobranca = unica();
		assertEquals(1, cobranca.getRetentativasPixAutomatico());
		assertEquals(hoje.plusDays(1), cobranca.getDataUltimaRetentativaPixAutomatico());
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, cobranca.getEtapaPixAutomatico());
		assertTrue(cobranca.getFalhaPixAutomatico().contains("(1/3)"), cobranca.getFalhaPixAutomatico());

		// Com a nova tentativa agendada no banco, nada de pedir outra.
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobrComTentativas(txid,
				tentativa(hoje.minusDays(1), "REJEITADA", "AM04"), tentativa(hoje.plusDays(1), "AGENDADA", null))));
		servico.processar();
		verify(pix, times(1)).solicitarRetentativa(anyLong(), anyString(), any());
	}

	@Test
	void codigoQueEncerraACobrNaoERetentado() {
		String txid = cobrAtiva();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobrComTentativas(txid,
				tentativa(LocalDate.now().minusDays(1), "REJEITADA", "MSUC"))));

		servico.processar();

		verify(pix, never()).solicitarRetentativa(anyLong(), anyString(), any());
	}

	@Test
	void bancoRecusaARetentativaENaoSeInsisteACadaRodada() {
		String txid = cobrAtiva();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobrComTentativas(txid,
				tentativa(LocalDate.now().minusDays(1), "REJEITADA", "AM04"))));
		when(pix.solicitarRetentativa(anyLong(), anyString(), any()))
				.thenThrow(new InterApiException("Política não permite retentativa.", null, 400));

		servico.processar();
		servico.processar();

		verify(pix, times(1)).solicitarRetentativa(anyLong(), anyString(), any());
		assertTrue(unica().getFalhaPixAutomatico().contains("recusou a retentativa"));
	}

	@Test
	void politicaDeRetentativaTresVezesEmDatasDistintasAteSeteDias() {
		LocalDate venc = LocalDate.of(2027, 1, 10);
		// Primeira: amanhã.
		assertEquals(LocalDate.of(2027, 1, 11),
				CobrancaPixAutomaticoImpl.proximaRetentativa(venc, venc, venc, 0, null));
		// Data distinta da última pedida, mesmo se a rodada for no mesmo dia.
		assertEquals(LocalDate.of(2027, 1, 12),
				CobrancaPixAutomaticoImpl.proximaRetentativa(venc, venc, venc, 1, LocalDate.of(2027, 1, 11)));
		// Até D+7 do vencimento original, inclusive.
		assertEquals(LocalDate.of(2027, 1, 17),
				CobrancaPixAutomaticoImpl.proximaRetentativa(LocalDate.of(2027, 1, 16), venc, null, 2, null));
		assertNull(CobrancaPixAutomaticoImpl.proximaRetentativa(LocalDate.of(2027, 1, 17), venc, null, 2, null));
		// No máximo 3.
		assertNull(CobrancaPixAutomaticoImpl.proximaRetentativa(venc, venc, venc, 3, LocalDate.of(2027, 1, 13)));
	}

	@Test
	void txidEDeterministicoAlfanumericoEDentroDoLimiteDoBacen() {
		String txid = CobrancaPixAutomaticoImpl.txid(17L, LocalDate.of(2027, 1, 1));
		assertEquals("GCPA000000000000017C202701", txid);
		assertTrue(txid.matches("[a-zA-Z0-9]{26,35}"), txid);
	}

	@Test
	void diaQueNaoExisteNoMesVaiParaOUltimoDia() {
		assertEquals(List.of(LocalDate.of(2027, 2, 28)), CobrancaPixAutomaticoImpl.vencimentosEntre(31,
				LocalDate.of(2027, 2, 25), LocalDate.of(2027, 3, 3)));
	}

	// ------------------------------------------------------------------ cenário

	private Unidade unidade(String numero) {
		Unidade unidade = new Unidade();
		unidade.setCondominio(condominio);
		unidade.setBloco("");
		unidade.setNumero(numero);
		return unidadeRepository.save(unidade);
	}

	private void autorizacao(Unidade unidade, SituacaoPixAutomaticoEnum situacao) {
		Pessoa pessoa = new Pessoa();
		pessoa.setNomeCompleto("Morador " + unidade.getNumero());
		pessoa.setEmail("morador" + unidade.getNumero() + "@teste.com");
		pessoa.setCpf("12345678909");
		pessoa.setCondominio(condominio);
		pessoa.setUnidade(unidade);
		pessoa = pessoaRepository.save(pessoa);

		AutorizacaoPixAutomatico autorizacao = new AutorizacaoPixAutomatico();
		autorizacao.setUnidade(unidade);
		autorizacao.setDevedor(pessoa);
		autorizacao.setIdRec(ID_REC);
		autorizacao.setContrato("COND1-UN" + unidade.getNumero());
		autorizacao.setSituacao(situacao);
		autorizacao.setValorMinimoRecebedor(new BigDecimal("850.00"));
		autorizacao.setDataInicial(LocalDate.now().minusMonths(1));
		autorizacaoRepository.save(autorizacao);
	}

	private void taxaExtra(BigDecimal valor, Integer parcelas, LocalDate cadastro) {
		TaxaExtra taxa = new TaxaExtra();
		taxa.setCondominio(condominio);
		taxa.setValorTaxaExtra(valor.doubleValue());
		taxa.setNumeroParcelas(parcelas);
		taxa.setDescricaoTaxa("Obra");
		taxa.setDataCadastro(data(cadastro.withDayOfMonth(15)));
		taxaExtraRepository.save(taxa);
	}

	private static Date data(LocalDate dia) {
		return Date.from(dia.atTime(12, 0).atZone(ZoneId.of("America/Sao_Paulo")).toInstant());
	}

	/** Cobr do mês já criada e aceita pelo banco do pagador. */
	private String cobrAtiva() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		when(pix.criarCobranca(anyLong(), anyString(), any())).thenAnswer(i -> cobr(i.getArgument(1), "ATIVA"));
		servico.processar();
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, unica().getEtapaPixAutomatico());
		return unica().getTxidPixAutomatico();
	}

	private static InterCobrancaRecorrente.Tentativa tentativa(LocalDate data, String status, String codigo) {
		return new InterCobrancaRecorrente.Tentativa(data.toString(), "AGND", status, "E000",
				codigo == null ? null : new InterCobrancaRecorrente.Rejeicao(codigo, "Recusada"));
	}

	private static InterCobrancaRecorrente cobrComTentativas(String txid, InterCobrancaRecorrente.Tentativa... tentativas) {
		return new InterCobrancaRecorrente(txid, ID_REC, "ATIVA", List.of(tentativas));
	}

	private CobrancaOrdinaria unica() {
		List<CobrancaOrdinaria> todas = cobrancaRepository.findAll();
		assertEquals(1, todas.size());
		return todas.get(0);
	}

	private static InterCobrancaRecorrente cobr(String txid, String status) {
		return new InterCobrancaRecorrente(txid, ID_REC, status);
	}

}
