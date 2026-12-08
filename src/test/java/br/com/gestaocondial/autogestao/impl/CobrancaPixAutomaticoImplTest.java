package br.com.gestaocondial.autogestao.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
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
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.dto.CobrancaOrdinariaDto;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.CondominioRepository;
import br.com.gestaocondial.autogestao.repository.EnderecoRepository;
import br.com.gestaocondial.autogestao.repository.PessoaRepository;
import br.com.gestaocondial.autogestao.repository.UnidadeRepository;
import br.com.gestaocondial.autogestao.service.CobrancaOrdinariaService;
import br.com.gestaocondial.autogestao.service.CobrancaPixAutomaticoService;
import br.com.gestaocondial.autogestao.service.SincronizacaoBancariaService;

/**
 * Troca do boleto do mês pela cobr do Pix Automático com o banco SIMULADO — nenhuma chamada real ao
 * Inter. Configurado como produção com só a unidade 101 liberada. O que se verifica, acima de tudo: o
 * boleto só é cancelado depois da cobr aceita, e a unidade nunca fica sem cobrança nem com duas.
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
	private CondominioRepository condominioRepository;

	@Autowired
	private EnderecoRepository enderecoRepository;

	@Autowired
	private PessoaRepository pessoaRepository;

	@Autowired
	private UnidadeRepository unidadeRepository;

	@MockitoBean
	private InterCobrancaClient banco;

	@MockitoBean
	private InterPixAutomaticoClient pix;

	private Unidade unidade101;

	private Unidade unidade102;

	private LocalDate hoje;

	@BeforeEach
	void prepararCenario() {
		hoje = LocalDate.now();
		Condominio condominio = new Condominio();
		condominio.setEndereco(enderecoRepository.save(new Endereco()));
		condominio.setPossuiTaxaExtra(false);
		condominio = condominioRepository.save(condominio);
		unidade101 = unidade(condominio, "101");
		unidade102 = unidade(condominio, "102");
		when(banco.integrado(any())).thenReturn(true);
	}

	@AfterEach
	void limparDados() {
		cobrancaRepository.deleteAll();
		autorizacaoRepository.deleteAll();
		pessoaRepository.deleteAll();
		unidadeRepository.deleteAll();
		condominioRepository.deleteAll();
		enderecoRepository.deleteAll();
	}

	@Test
	void trocaCompletaCobrDepoisBoletoCanceladoDepoisPaga() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = boleto(unidade101, "cod-101", hoje.plusDays(6), 1000.0);
		String txid = CobrancaPixAutomaticoImpl.txid(unidade101.getId(), boleto.getCompetencia());
		when(pix.criarCobranca(anyLong(), eq(txid), any())).thenReturn(cobr(txid, "CRIADA"));

		// Rodada 1: cria a cobr com o valor e o vencimento do boleto; o boleto ainda vale.
		servico.processar();
		ArgumentCaptor<NovaCobranca> enviada = ArgumentCaptor.forClass(NovaCobranca.class);
		verify(pix).criarCobranca(anyLong(), eq(txid), enviada.capture());
		assertEquals(ID_REC, enviada.getValue().idRec());
		assertEquals(boleto.getDataVencimento(), enviada.getValue().dataDeVencimento());
		assertEquals(0, new BigDecimal("1000.00").compareTo(enviada.getValue().valor()));
		verify(pix, never()).cancelarBoleto(anyLong(), anyString(), anyString());
		assertEquals(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, recarregar(boleto).getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.BOLETO, recarregar(boleto).getOrigemCobranca());

		// Rodada 2: cobr aceita → confere o boleto em aberto e só então o cancela.
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "ATIVA")));
		when(banco.recuperar(anyLong(), eq("cod-101"))).thenReturn(boletoNoBanco("cod-101", "A_RECEBER"));
		servico.processar();
		InOrder ordem = inOrder(pix, banco);
		ordem.verify(pix).criarCobranca(anyLong(), eq(txid), any());
		ordem.verify(banco).recuperar(anyLong(), eq("cod-101"));
		ordem.verify(pix).cancelarBoleto(anyLong(), eq("cod-101"), anyString());
		CobrancaOrdinaria trocada = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, trocada.getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, trocada.getOrigemCobranca());

		// Rodada 3: cobr liquidada → paga. Nenhuma cobr nova para a mesma competência.
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "CONCLUIDA")));
		servico.processar();
		CobrancaOrdinaria paga = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.PAGA, paga.getEtapaPixAutomatico());
		assertNotNull(paga.getDataPagamento());
		assertEquals("PIX", paga.getOrigemRecebimento());
		verify(pix, times(1)).criarCobranca(anyLong(), anyString(), any());
		verify(pix, times(1)).cancelarBoleto(anyLong(), anyString(), anyString());
		assertEquals(1, cobrancaRepository.count());
	}

	@Test
	void txidEDeterministicoAlfanumericoEDentroDoLimiteDoBacen() {
		String txid = CobrancaPixAutomaticoImpl.txid(17L, LocalDate.of(2027, 1, 1));
		assertEquals("GCPA000000000000017C202701", txid);
		assertTrue(txid.matches("[a-zA-Z0-9]{26,35}"), txid);
		assertEquals(txid, CobrancaPixAutomaticoImpl.txid(17L, LocalDate.of(2027, 1, 1)));
	}

	@Test
	void vencimentoAlemDeD7AindaNaoGeraCobr() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		boleto(unidade101, "cod-longe", hoje.plusDays(8), 1000.0);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
	}

	@Test
	void vencimentoAMenosDeDoisDiasNaoGeraCobr() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		boleto(unidade101, "cod-perto", hoje.plusDays(1), 1000.0);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
	}

	@Test
	void unidadeForaDaListaLiberadaNaoEscreveNada() {
		autorizacao(unidade102, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = boleto(unidade102, "cod-102", hoje.plusDays(5), 1000.0);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
		assertNull(recarregar(boleto).getEtapaPixAutomatico());
	}

	@Test
	void autorizacaoAindaNaoAprovadaNaoGeraCobr() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.CRIADA);
		boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0);

		servico.processar();

		verify(pix, never()).criarCobranca(anyLong(), anyString(), any());
	}

	@Test
	void cobrNaoAceitaAteAVesperaECanceladaEOBoletoContinua() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = emEtapa(boleto(unidade101, "cod-101", hoje.plusDays(1), 1000.0), autorizacao,
				EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE);
		String txid = boleto.getTxidPixAutomatico();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "CRIADA")));
		when(pix.cancelarCobranca(anyLong(), eq(txid))).thenReturn(cobr(txid, "CANCELADA"));

		servico.processar();

		verify(pix).cancelarCobranca(anyLong(), eq(txid));
		verify(pix, never()).cancelarBoleto(anyLong(), anyString(), anyString());
		CobrancaOrdinaria depois = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.DESFEITA, depois.getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.BOLETO, depois.getOrigemCobranca());
	}

	@Test
	void boletoPagoAntesDaTrocaDesfazACobrEnaoCancelaOBoleto() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = emEtapa(boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0), autorizacao,
				EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE);
		String txid = boleto.getTxidPixAutomatico();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "ATIVA")));
		when(banco.recuperar(anyLong(), eq("cod-101"))).thenReturn(boletoNoBanco("cod-101", "RECEBIDO"));
		when(pix.cancelarCobranca(anyLong(), eq(txid))).thenReturn(cobr(txid, "CANCELADA"));

		servico.processar();

		verify(pix, never()).cancelarBoleto(anyLong(), anyString(), anyString());
		verify(pix).cancelarCobranca(anyLong(), eq(txid));
		assertEquals(EtapaPixAutomaticoEnum.DESFEITA, recarregar(boleto).getEtapaPixAutomatico());
	}

	@Test
	void recusaDefinitivaDoBancoNaCriacaoDeixaOBoleto() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0);
		when(pix.criarCobranca(anyLong(), anyString(), any()))
				.thenThrow(new InterApiException("HTTP 400", null, 400));

		servico.processar();

		CobrancaOrdinaria depois = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.FALHOU, depois.getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.BOLETO, depois.getOrigemCobranca());
		verify(pix, never()).cancelarBoleto(anyLong(), anyString(), anyString());
	}

	@Test
	void falhaTemporariaNaCriacaoRetomaComOMesmoTxid() {
		autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0);
		String txid = CobrancaPixAutomaticoImpl.txid(unidade101.getId(), boleto.getCompetencia());
		when(pix.criarCobranca(anyLong(), eq(txid), any()))
				.thenThrow(new InterApiException("HTTP 503", null, 503))
				.thenReturn(cobr(txid, "CRIADA"));

		servico.processar();
		assertEquals(EtapaPixAutomaticoEnum.AGENDANDO, recarregar(boleto).getEtapaPixAutomatico());

		// Próxima rodada: o banco não conhece o txid → repete o PUT com o MESMO txid.
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.empty());
		servico.processar();

		verify(pix, times(2)).criarCobranca(anyLong(), eq(txid), any());
		CobrancaOrdinaria depois = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, depois.getEtapaPixAutomatico());
		assertEquals(2, depois.getTentativasPixAutomatico());
	}

	@Test
	void falhaAoCancelarOBoletoERetomadaSemCancelarDuasVezes() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = emEtapa(boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0), autorizacao,
				EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE);
		String txid = boleto.getTxidPixAutomatico();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "ATIVA")));
		when(banco.recuperar(anyLong(), eq("cod-101"))).thenReturn(boletoNoBanco("cod-101", "A_RECEBER"));
		doThrow(new InterApiException("timeout")).when(pix).cancelarBoleto(anyLong(), eq("cod-101"), anyString());

		servico.processar();
		assertEquals(EtapaPixAutomaticoEnum.CANCELANDO_BOLETO, recarregar(boleto).getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.BOLETO, recarregar(boleto).getOrigemCobranca());

		// O cancelamento tinha chegado ao banco: na rodada seguinte o boleto já aparece cancelado.
		when(banco.recuperar(anyLong(), eq("cod-101"))).thenReturn(boletoNoBanco("cod-101", "CANCELADO"));
		servico.processar();

		verify(pix, times(1)).cancelarBoleto(anyLong(), anyString(), anyString());
		CobrancaOrdinaria depois = recarregar(boleto);
		assertEquals(EtapaPixAutomaticoEnum.ATIVA, depois.getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, depois.getOrigemCobranca());
	}

	@Test
	void cobrRecusadaDepoisDaTrocaFicaNaoPaga() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = emEtapa(boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0), autorizacao,
				EtapaPixAutomaticoEnum.ATIVA);
		String txid = boleto.getTxidPixAutomatico();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "REJEITADA")));

		servico.processar();

		assertEquals(EtapaPixAutomaticoEnum.NAO_PAGA, recarregar(boleto).getEtapaPixAutomatico());
	}

	@Test
	void sincronizacaoDosBoletosIgnoraACobrancaTrocadaEATelaEscondeOBoleto() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(unidade101, SituacaoPixAutomaticoEnum.APROVADA);
		CobrancaOrdinaria boleto = boleto(unidade101, "cod-101", hoje.plusDays(5), 1000.0);
		boleto.setLinhaDigitavel("23790000000000000000000000000000000000000000000");
		boleto.setPixCopiaCola("000201...");
		boleto = emEtapa(cobrancaRepository.save(boleto), autorizacao, EtapaPixAutomaticoEnum.ATIVA);
		boleto.setOrigemCobranca(OrigemCobrancaEnum.PIX_AUTOMATICO);
		boleto = cobrancaRepository.save(boleto);

		sincronizacao.sincronizarPendentes(null);
		verify(banco, never()).recuperar(anyLong(), eq("cod-101"));

		CobrancaOrdinariaDto dto = cobrancas.findCobranca(boleto.getId());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, dto.getOrigemCobranca());
		assertNull(dto.getLinhaDigitavel());
		assertNull(dto.getPixCopiaCola());
		assertEquals(Boolean.FALSE, dto.getPodeVerBoleto());
	}

	// ------------------------------------------------------------------ cenário

	private Unidade unidade(Condominio dono, String numero) {
		Unidade unidade = new Unidade();
		unidade.setCondominio(dono);
		unidade.setBloco("");
		unidade.setNumero(numero);
		return unidadeRepository.save(unidade);
	}

	private AutorizacaoPixAutomatico autorizacao(Unidade unidade, SituacaoPixAutomaticoEnum situacao) {
		Pessoa pessoa = new Pessoa();
		pessoa.setNomeCompleto("Morador " + unidade.getNumero());
		pessoa.setEmail("morador" + unidade.getNumero() + "@teste.com");
		pessoa.setCpf("12345678909");
		pessoa.setCondominio(unidade.getCondominio());
		pessoa.setUnidade(unidade);
		pessoa = pessoaRepository.save(pessoa);

		AutorizacaoPixAutomatico autorizacao = new AutorizacaoPixAutomatico();
		autorizacao.setUnidade(unidade);
		autorizacao.setDevedor(pessoa);
		autorizacao.setIdRec(ID_REC);
		autorizacao.setContrato("COND1-UN" + unidade.getNumero());
		autorizacao.setSituacao(situacao);
		autorizacao.setValorMinimoRecebedor(new BigDecimal("1000.00"));
		autorizacao.setDataInicial(hoje.minusMonths(1));
		return autorizacaoRepository.save(autorizacao);
	}

	private CobrancaOrdinaria boleto(Unidade unidade, String codigo, LocalDate vencimento, Double valor) {
		CobrancaOrdinaria cobranca = new CobrancaOrdinaria();
		cobranca.setUnidade(unidade);
		cobranca.setCompetencia(vencimento.withDayOfMonth(1));
		cobranca.setDataVencimento(vencimento);
		cobranca.setCodigoSolicitacao(codigo);
		cobranca.setSituacaoBanco("A_RECEBER");
		cobranca.setValor(valor);
		return cobrancaRepository.save(cobranca);
	}

	private CobrancaOrdinaria emEtapa(CobrancaOrdinaria cobranca, AutorizacaoPixAutomatico autorizacao,
			EtapaPixAutomaticoEnum etapa) {
		cobranca.setAutorizacaoPixAutomatico(autorizacao);
		cobranca.setTxidPixAutomatico(
				CobrancaPixAutomaticoImpl.txid(cobranca.getUnidade().getId(), cobranca.getCompetencia()));
		cobranca.setEtapaPixAutomatico(etapa);
		return cobrancaRepository.save(cobranca);
	}

	private CobrancaOrdinaria recarregar(CobrancaOrdinaria cobranca) {
		return cobrancaRepository.findById(cobranca.getId()).orElseThrow();
	}

	private static InterCobrancaRecorrente cobr(String txid, String status) {
		return new InterCobrancaRecorrente(txid, ID_REC, status);
	}

	private static InterCobranca boletoNoBanco(String codigo, String situacao) {
		return new InterCobranca(new InterCobranca.Cobranca(codigo, "101-26", situacao, null, null, null, null, null,
				null), null, null);
	}

}
