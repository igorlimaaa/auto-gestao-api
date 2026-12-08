package br.com.gestaocondial.autogestao.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import br.com.gestaocondial.autogestao.banking.InterCobrancaClient.NovoBoleto;
import br.com.gestaocondial.autogestao.banking.InterCobrancaRecorrente;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Endereco;
import br.com.gestaocondial.autogestao.domain.Pessoa;
import br.com.gestaocondial.autogestao.domain.TaxaExtra;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.dto.CobrancaOrdinariaDto;
import br.com.gestaocondial.autogestao.enumeration.EtapaBoletoEnum;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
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

/**
 * Emissão dos boletos do mês pelo sistema, com o banco SIMULADO — nenhuma chamada real ao Inter.
 * Configurado como produção, com só a unidade 101 liberada (Pix e boleto). Condomínio: taxa 850, juros 1%
 * ao mês, multa 2%.
 */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@TestPropertySource(properties = { "banking.inter.pix-automatico.habilitado=true",
		"banking.inter.url-base=https://cdpj.partners.bancointer.com.br",
		"banking.inter.pix-automatico.unidades-liberadas=101",
		"banking.inter.emissao-boleto.habilitado=true",
		"banking.inter.emissao-boleto.unidades-liberadas=101",
		"banking.inter.pix-automatico.cron-cobranca=-", "banking.inter.emissao-boleto.cron=-" })
class EmissaoDeBoletoImplTest {

	private static final String ID_REC = "RR1234567890123456789012345AB";

	private static final String CODIGO = "c0d1g0-do-boleto";

	@Autowired
	private EmissaoDeBoletoImpl emissao;

	@Autowired
	private CobrancaPixAutomaticoService pixAutomatico;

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

	private LocalDate hoje;

	@BeforeEach
	void prepararCenario() {
		hoje = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
		Endereco endereco = new Endereco(null, 50710265L, "Rua Pio IX, 496", "Edifício Antália", "Torre", "Recife",
				"PE");
		condominio = new Condominio();
		condominio.setEndereco(enderecoRepository.save(endereco));
		condominio.setPossuiTaxaExtra(false);
		condominio.setValorTaxaCondominial(850.0);
		condominio.setValorJuros(1.0);
		condominio.setValorMulta(2.0);
		condominio.setDiaVencimentoTaxaOrdinaria(hoje.plusDays(10).getDayOfMonth());
		condominio = condominioRepository.save(condominio);
		unidade101 = unidade("101");
		unidade("102");
		when(banco.integrado(any())).thenReturn(true);
		when(banco.listar(anyLong(), any(), any())).thenReturn(List.of());
		when(banco.emitir(anyLong(), any())).thenReturn(CODIGO);
		when(banco.recuperar(anyLong(), eq(CODIGO))).thenReturn(detalhe(CODIGO));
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

	// ------------------------------------------------------------------ D-15, sem Pix Automático

	@Test
	void semPixOBoletoSaiQuinzeDiasAntesComMultaEJurosDoCondominio() {
		morador(unidade101);
		LocalDate vencimento = hoje.plusDays(10);

		emissao.processar(hoje.atTime(9, 0));

		ArgumentCaptor<NovoBoleto> enviado = ArgumentCaptor.forClass(NovoBoleto.class);
		verify(banco).emitir(anyLong(), enviado.capture());
		NovoBoleto boleto = enviado.getValue();
		assertEquals("101-" + vencimento.format(DateTimeFormatter.ofPattern("MMyy")), boleto.seuNumero());
		assertEquals(0, new BigDecimal("850.00").compareTo(boleto.valorNominal()));
		assertEquals(vencimento.toString(), boleto.dataVencimento());
		assertEquals(60, boleto.numDiasAgenda());
		assertEquals("PERCENTUAL", boleto.multa().codigo());
		assertEquals(0, new BigDecimal("2").compareTo(boleto.multa().taxa()));
		assertEquals("TAXAMENSAL", boleto.mora().codigo());
		assertEquals(0, new BigDecimal("1").compareTo(boleto.mora().taxa()));
		assertEquals("12345678909", boleto.pagador().cpfCnpj());
		assertEquals("FISICA", boleto.pagador().tipoPessoa());
		assertEquals("Rua Pio IX, 496", boleto.pagador().endereco());
		assertEquals("Torre", boleto.pagador().bairro());
		assertEquals("Recife", boleto.pagador().cidade());
		assertEquals("PE", boleto.pagador().uf());
		assertEquals("50710265", boleto.pagador().cep());
		assertTrue(boleto.pagador().complemento().startsWith("Unidade 101"), boleto.pagador().complemento());

		CobrancaOrdinaria gerada = unica();
		assertEquals(OrigemCobrancaEnum.BOLETO, gerada.getOrigemCobranca());
		assertEquals(EtapaBoletoEnum.EMITIDO, gerada.getEtapaBoleto());
		assertEquals(CODIGO, gerada.getCodigoSolicitacao());
		assertEquals("linha", gerada.getLinhaDigitavel());
		assertEquals(vencimento.withDayOfMonth(1), gerada.getCompetencia());

		// Rodada seguinte: nada de segundo boleto.
		emissao.processar(hoje.atTime(10, 0));
		verify(banco, times(1)).emitir(anyLong(), any());

		CobrancaOrdinariaDto dto = cobrancas.findCobranca(gerada.getId());
		assertEquals(EtapaBoletoEnum.EMITIDO, dto.getEtapaBoleto());
		assertEquals("linha", dto.getLinhaDigitavel());
	}

	@Test
	void vencimentoAlemDeD15AindaNaoEmite() {
		condominio.setDiaVencimentoTaxaOrdinaria(hoje.plusDays(20).getDayOfMonth());
		condominioRepository.save(condominio);
		morador(unidade101);

		emissao.processar(hoje.atTime(9, 0));

		verify(banco, never()).emitir(anyLong(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void unidadeForaDaListaLiberadaNaoRecebeBoleto() {
		Unidade unidade102 = unidadeRepository.findByCondominioIdAndNumero(condominio.getId(), "102").get(0);
		morador(unidade102);

		emissao.processar(hoje.atTime(9, 0));

		verify(banco, never()).emitir(anyLong(), any());
	}

	@Test
	void unidadeComPixAprovadoNaoRecebeBoletoNoD15() {
		autorizacao(morador(unidade101));

		emissao.processar(hoje.atTime(9, 0));

		verify(banco, never()).emitir(anyLong(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void enderecoSemCidadeNaoEmite() {
		Endereco endereco = condominio.getEndereco();
		endereco.setCidade(null);
		enderecoRepository.save(endereco);
		morador(unidade101);

		emissao.processar(hoje.atTime(9, 0));

		verify(banco, never()).emitir(anyLong(), any());
		assertEquals(0, cobrancaRepository.count());
	}

	@Test
	void unidadeIsentaRecebeBoletoSoComATaxaExtra() {
		condominio.setPossuiTaxaExtra(true);
		condominio = condominioRepository.save(condominio);
		TaxaExtra taxa = new TaxaExtra();
		taxa.setCondominio(condominio);
		taxa.setValorTaxaExtra(300.0);
		taxa.setNumeroParcelas(3);
		taxa.setDescricaoTaxa("Obra");
		taxa.setDataCadastro(Date.from(hoje.plusDays(10).withDayOfMonth(1).minusMonths(1).atTime(12, 0)
				.atZone(ZoneId.of("America/Sao_Paulo")).toInstant()));
		taxaExtraRepository.save(taxa);
		unidade101.setPercentualDescontoTaxa(new BigDecimal("100"));
		unidade101 = unidadeRepository.save(unidade101);
		morador(unidade101);

		emissao.processar(hoje.atTime(9, 0));

		ArgumentCaptor<NovoBoleto> enviado = ArgumentCaptor.forClass(NovoBoleto.class);
		verify(banco).emitir(anyLong(), enviado.capture());
		assertEquals(0, new BigDecimal("100.00").compareTo(enviado.getValue().valorNominal()));
		assertTrue(enviado.getValue().mensagem().linha1().startsWith("Taxa extra"));
	}

	// ------------------------------------------------------------------ emissão interrompida

	@Test
	void falhaIncertaNaoEmiteDeNovoQuandoOBancoJaTemOBoleto() {
		morador(unidade101);
		when(banco.emitir(anyLong(), any())).thenThrow(new InterApiException("timeout"));

		emissao.processar(hoje.atTime(9, 0));
		CobrancaOrdinaria interrompida = unica();
		assertEquals(EtapaBoletoEnum.EMITINDO, interrompida.getEtapaBoleto());
		assertNull(interrompida.getCodigoSolicitacao());

		// O banco tinha emitido: a rodada seguinte acha o boleto pela listagem e não emite outro.
		when(banco.listar(anyLong(), any(), any())).thenReturn(List.of(new InterCobranca(
				new InterCobranca.Cobranca(CODIGO, interrompida.getSeuNumero(), "A_RECEBER", null, null,
						interrompida.getDataVencimento(), new BigDecimal("850"), null, null),
				null, null)));
		emissao.processar(hoje.atTime(10, 0));

		verify(banco, times(1)).emitir(anyLong(), any());
		CobrancaOrdinaria emitida = unica();
		assertEquals(EtapaBoletoEnum.EMITIDO, emitida.getEtapaBoleto());
		assertEquals(CODIGO, emitida.getCodigoSolicitacao());
	}

	@Test
	void boletoDoInternetBankingAindaNaoImportadoNaoGeraOutro() {
		morador(unidade101);
		// O boleto do mês já existe no banco (recorrência antiga, seuNumero "101-AA"), mas a importação ainda
		// não o trouxe: a emissão acha pela listagem e só aponta para ele.
		when(banco.listar(anyLong(), any(), any())).thenAnswer(inv -> {
			LocalDate vencimento = inv.getArgument(1);
			return List.of(new InterCobranca(new InterCobranca.Cobranca(CODIGO,
					"101-" + String.format("%02d", vencimento.getYear() % 100), "A_RECEBER", null, null, vencimento,
					new BigDecimal("850"), null, null), null, null));
		});

		emissao.processar(hoje.atTime(9, 0));

		verify(banco, never()).emitir(anyLong(), any());
		CobrancaOrdinaria ligada = unica();
		assertEquals(EtapaBoletoEnum.EMITIDO, ligada.getEtapaBoleto());
		assertEquals(CODIGO, ligada.getCodigoSolicitacao());
	}

	@Test
	void recusaDoBancoMarcaFalhou() {
		morador(unidade101);
		when(banco.emitir(anyLong(), any())).thenThrow(new InterApiException("HTTP 400", null, 400));

		emissao.processar(hoje.atTime(9, 0));
		emissao.processar(hoje.atTime(10, 0));

		verify(banco, times(1)).emitir(anyLong(), any());
		CobrancaOrdinaria falhou = unica();
		assertEquals(EtapaBoletoEnum.FALHOU, falhou.getEtapaBoleto());
		assertTrue(falhou.getFalhaBoleto().startsWith("Banco recusou o boleto"));
	}

	// ------------------------------------------------------------------ Pix não pago até as 16h

	@Test
	void pixNaoPagoAteAs16hViraBoletoComOMesmoVencimento() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje, EtapaPixAutomaticoEnum.ATIVA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenReturn(Optional.of(cobr(cobranca.getTxidPixAutomatico(), "ATIVA")));
		when(pix.cancelarCobranca(anyLong(), anyString()))
				.thenAnswer(i -> cobr(i.getArgument(1), "CANCELADA"));

		emissao.processar(hoje.atTime(LocalTime.of(15, 59)));
		verify(banco, never()).emitir(anyLong(), any());

		emissao.processar(hoje.atTime(LocalTime.of(16, 0)));

		verify(pix).cancelarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico()));
		ArgumentCaptor<NovoBoleto> enviado = ArgumentCaptor.forClass(NovoBoleto.class);
		verify(banco).emitir(anyLong(), enviado.capture());
		assertEquals(hoje.toString(), enviado.getValue().dataVencimento());
		assertEquals("PERCENTUAL", enviado.getValue().multa().codigo());
		CobrancaOrdinaria trocada = unica();
		assertEquals(OrigemCobrancaEnum.BOLETO, trocada.getOrigemCobranca());
		assertEquals(EtapaPixAutomaticoEnum.SUBSTITUIDA_POR_BOLETO, trocada.getEtapaPixAutomatico());
		assertEquals(EtapaBoletoEnum.EMITIDO, trocada.getEtapaBoleto());
		assertEquals("CANCELADA", trocada.getSituacaoCobr());
		assertEquals(CODIGO, trocada.getCodigoSolicitacao());
	}

	@Test
	void pixJaPagoNaHoraDeEmitirNaoGeraBoleto() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje, EtapaPixAutomaticoEnum.ATIVA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenReturn(Optional.of(cobr(cobranca.getTxidPixAutomatico(), "CONCLUIDA")));

		emissao.processar(hoje.atTime(17, 0));

		verify(banco, never()).emitir(anyLong(), any());
		verify(pix, never()).cancelarCobranca(anyLong(), anyString());
		assertEquals(EtapaPixAutomaticoEnum.PAGA, unica().getEtapaPixAutomatico());
	}

	@Test
	void bancoNaoDeixaCancelarACobrEOBoletoSaiAssimMesmo() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje, EtapaPixAutomaticoEnum.ATIVA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenReturn(Optional.of(cobr(cobranca.getTxidPixAutomatico(), "ATIVA")));
		when(pix.cancelarCobranca(anyLong(), anyString())).thenThrow(new InterApiException("HTTP 400", null, 400));

		emissao.processar(hoje.atTime(16, 30));

		verify(banco).emitir(anyLong(), any());
		assertEquals(EtapaPixAutomaticoEnum.SUBSTITUIDA_POR_BOLETO, unica().getEtapaPixAutomatico());
	}

	@Test
	void consultaDaCobrFalhandoNaoEmiteNada() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje, EtapaPixAutomaticoEnum.ATIVA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenThrow(new InterApiException("HTTP 503", null, 503));

		emissao.processar(hoje.atTime(16, 30));

		verify(banco, never()).emitir(anyLong(), any());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, unica().getOrigemCobranca());
	}

	@Test
	void pixQueFalhouAntesDoVencimentoViraBoletoNaHora() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje.plusDays(5), EtapaPixAutomaticoEnum.NAO_PAGA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenReturn(Optional.of(cobr(cobranca.getTxidPixAutomatico(), "REJEITADA")));

		emissao.processar(hoje.atTime(9, 0));

		ArgumentCaptor<NovoBoleto> enviado = ArgumentCaptor.forClass(NovoBoleto.class);
		verify(banco).emitir(anyLong(), enviado.capture());
		assertEquals(hoje.plusDays(5).toString(), enviado.getValue().dataVencimento());
	}

	@Test
	void vencimentoJaPassadoUsaADataDeHoje() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje.minusDays(2), EtapaPixAutomaticoEnum.ATIVA);
		when(pix.consultarCobranca(anyLong(), eq(cobranca.getTxidPixAutomatico())))
				.thenReturn(Optional.of(cobr(cobranca.getTxidPixAutomatico(), "EXPIRADA")));

		emissao.processar(hoje.atTime(9, 0));

		ArgumentCaptor<NovoBoleto> enviado = ArgumentCaptor.forClass(NovoBoleto.class);
		verify(banco).emitir(anyLong(), enviado.capture());
		assertEquals(hoje.toString(), enviado.getValue().dataVencimento());
	}

	// ------------------------------------------------------------------ Pix liquidou depois do boleto

	@Test
	void cobrQueLiquidaDepoisDoBoletoCancelaOBoleto() {
		AutorizacaoPixAutomatico autorizacao = autorizacao(morador(unidade101));
		CobrancaOrdinaria cobranca = cobrancaDoPix(autorizacao, hoje, EtapaPixAutomaticoEnum.ATIVA);
		String txid = cobranca.getTxidPixAutomatico();
		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "ATIVA")));
		when(pix.cancelarCobranca(anyLong(), anyString())).thenThrow(new InterApiException("HTTP 400", null, 400));
		emissao.processar(hoje.atTime(16, 30));
		assertEquals(EtapaPixAutomaticoEnum.SUBSTITUIDA_POR_BOLETO, unica().getEtapaPixAutomatico());

		when(pix.consultarCobranca(anyLong(), eq(txid))).thenReturn(Optional.of(cobr(txid, "CONCLUIDA")));
		pixAutomatico.processar();

		verify(banco).cancelar(anyLong(), eq(CODIGO), anyString());
		CobrancaOrdinaria paga = unica();
		assertEquals(EtapaPixAutomaticoEnum.PAGA, paga.getEtapaPixAutomatico());
		assertEquals(OrigemCobrancaEnum.PIX_AUTOMATICO, paga.getOrigemCobranca());
		assertEquals("PIX", paga.getOrigemRecebimento());
	}

	@Test
	void horaLimiteEOVencimentoDecidemQuandoOPixViraBoleto() {
		LocalDate dia = LocalDate.of(2027, 1, 10);
		LocalTime limite = LocalTime.of(16, 0);
		assertTrue(!EmissaoDeBoletoImpl.devidaAoBoleto(EtapaPixAutomaticoEnum.ATIVA, dia, LocalDateTime.of(dia,
				LocalTime.of(15, 59)), limite));
		assertTrue(EmissaoDeBoletoImpl.devidaAoBoleto(EtapaPixAutomaticoEnum.ATIVA, dia, LocalDateTime.of(dia, limite),
				limite));
		assertTrue(EmissaoDeBoletoImpl.devidaAoBoleto(EtapaPixAutomaticoEnum.ATIVA, dia,
				LocalDateTime.of(dia.plusDays(1), LocalTime.of(8, 0)), limite));
		assertTrue(EmissaoDeBoletoImpl.devidaAoBoleto(EtapaPixAutomaticoEnum.FALHOU, dia,
				LocalDateTime.of(dia.minusDays(5), LocalTime.of(8, 0)), limite));
		assertTrue(!EmissaoDeBoletoImpl.devidaAoBoleto(EtapaPixAutomaticoEnum.AGUARDANDO_ACEITE, dia,
				LocalDateTime.of(dia.minusDays(1), LocalTime.of(20, 0)), limite));
	}

	// ------------------------------------------------------------------ cenário

	private Unidade unidade(String numero) {
		Unidade unidade = new Unidade();
		unidade.setCondominio(condominio);
		unidade.setBloco("");
		unidade.setNumero(numero);
		return unidadeRepository.save(unidade);
	}

	private Pessoa morador(Unidade unidade) {
		Pessoa pessoa = new Pessoa();
		// Endereço próprio do morador, completo: a emissão tem que ignorá-lo e usar o do condomínio.
		pessoa.setEndereco(enderecoRepository.save(new Endereco(null, 1001000L, "Av. Paulista, 1000", null,
				"Bela Vista", "São Paulo", "SP")));
		pessoa.setNomeCompleto("Morador " + unidade.getNumero());
		pessoa.setEmail("morador" + unidade.getNumero() + "@teste.com");
		pessoa.setCpf("123.456.789-09");
		pessoa.setCondominio(condominio);
		pessoa.setUnidade(unidade);
		return pessoaRepository.save(pessoa);
	}

	private AutorizacaoPixAutomatico autorizacao(Pessoa devedor) {
		AutorizacaoPixAutomatico autorizacao = new AutorizacaoPixAutomatico();
		autorizacao.setUnidade(devedor.getUnidade());
		autorizacao.setDevedor(devedor);
		autorizacao.setIdRec(ID_REC);
		autorizacao.setContrato("COND1-UN" + devedor.getUnidade().getNumero());
		autorizacao.setSituacao(SituacaoPixAutomaticoEnum.APROVADA);
		autorizacao.setValorMinimoRecebedor(new BigDecimal("850.00"));
		autorizacao.setDataInicial(hoje.minusMonths(1));
		return autorizacaoRepository.save(autorizacao);
	}

	private CobrancaOrdinaria cobrancaDoPix(AutorizacaoPixAutomatico autorizacao, LocalDate vencimento,
			EtapaPixAutomaticoEnum etapa) {
		CobrancaOrdinaria cobranca = new CobrancaOrdinaria();
		cobranca.setUnidade(autorizacao.getUnidade());
		cobranca.setCompetencia(vencimento.withDayOfMonth(1));
		cobranca.setDataVencimento(vencimento);
		cobranca.setValor(850.0);
		cobranca.setOrigemCobranca(OrigemCobrancaEnum.PIX_AUTOMATICO);
		cobranca.setAutorizacaoPixAutomatico(autorizacao);
		cobranca.setEtapaPixAutomatico(etapa);
		cobranca.setTxidPixAutomatico(
				CobrancaPixAutomaticoImpl.txid(autorizacao.getUnidade().getId(), vencimento.withDayOfMonth(1)));
		return cobrancaRepository.save(cobranca);
	}

	private CobrancaOrdinaria unica() {
		List<CobrancaOrdinaria> todas = cobrancaRepository.findAll();
		assertEquals(1, todas.size());
		return todas.get(0);
	}

	private static InterCobrancaRecorrente cobr(String txid, String status) {
		return new InterCobrancaRecorrente(txid, ID_REC, status);
	}

	private static InterCobranca detalhe(String codigo) {
		return new InterCobranca(
				new InterCobranca.Cobranca(codigo, null, "A_RECEBER", null, null, null, null, null, null),
				new InterCobranca.Boleto("nn", "linha", "barras"), new InterCobranca.Pix("tx", "copia"));
	}

}
