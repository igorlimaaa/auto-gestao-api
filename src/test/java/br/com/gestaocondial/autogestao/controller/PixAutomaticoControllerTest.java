package br.com.gestaocondial.autogestao.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import br.com.gestaocondial.autogestao.banking.InterCobrancaClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient;
import br.com.gestaocondial.autogestao.banking.InterPixAutomaticoClient.NovaRecorrencia;
import br.com.gestaocondial.autogestao.banking.InterRecorrencia;
import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Endereco;
import br.com.gestaocondial.autogestao.domain.Pessoa;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.repository.AutorizacaoPixAutomaticoRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.CondominioRepository;
import br.com.gestaocondial.autogestao.repository.EnderecoRepository;
import br.com.gestaocondial.autogestao.repository.PessoaRepository;
import br.com.gestaocondial.autogestao.repository.UnidadeRepository;
import br.com.gestaocondial.autogestao.service.PixAutomaticoService;

/**
 * Pix Automático com o banco SIMULADO (nenhuma chamada real ao Inter): quem ativa, vê e cancela; a
 * trava por unidade liberada (configurada como produção, só a 101); e o acompanhamento.
 */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestPropertySource(properties = { "banking.inter.pix-automatico.habilitado=true",
		"banking.inter.url-base=https://cdpj.partners.bancointer.com.br",
		"banking.inter.pix-automatico.unidades-liberadas=101" })
class PixAutomaticoControllerTest {

	private static final String COPIA_E_COLA = "00020101021226180014BR.GOV.BCB.PIX...6304ABCD";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private PixAutomaticoService pixAutomaticoService;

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

	private Condominio condominio;

	private Unidade unidade101;

	private Unidade unidade102;

	@BeforeEach
	void prepararCenario() {
		condominio = novoCondominio();
		unidade101 = unidade(condominio, "101");
		unidade102 = unidade(condominio, "102");
		morador("morador101@teste.com", unidade101, "123.456.789-09");
		morador("morador102@teste.com", unidade102, "98765432100");
		cobranca(unidade101, "cod-101", LocalDate.now().minusMonths(1).withDayOfMonth(10), 850.0);
		cobranca(unidade102, "cod-102", LocalDate.now().minusMonths(1).withDayOfMonth(10), 850.0);

		when(banco.integrado(any())).thenReturn(true);
		when(pix.criarLocation(any())).thenReturn(555L);
		when(pix.criarRecorrencia(any(), any())).thenReturn("RRTESTE101");
		when(pix.consultarRecorrencia(any(), eq("RRTESTE101")))
				.thenReturn(new InterRecorrencia("RRTESTE101", "CRIADA", new InterRecorrencia.DadosQr("JORNADA_2", COPIA_E_COLA)));
		when(pix.cancelarRecorrencia(any(), eq("RRTESTE101")))
				.thenReturn(new InterRecorrencia("RRTESTE101", "CANCELADA", null));
	}

	@AfterEach
	void limparDados() {
		SecurityContextHolder.clearContext();
		autorizacaoRepository.deleteAll();
		cobrancaRepository.deleteAll();
		pessoaRepository.deleteAll();
		unidadeRepository.deleteAll();
		condominioRepository.deleteAll();
		enderecoRepository.deleteAll();
	}

	// ------------------------------------------------------------------ ativar

	@Test
	void moradorAtivaAPropriaUnidadeERecebeOCopiaECola() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.situacao").value("CRIADA"))
				.andExpect(jsonPath("$.pixCopiaECola").value(COPIA_E_COLA))
				.andExpect(jsonPath("$.valorMinimoRecebedor").value(1000.0))
				.andExpect(jsonPath("$.podeCancelar").value(true));

		ArgumentCaptor<NovaRecorrencia> enviada = ArgumentCaptor.forClass(NovaRecorrencia.class);
		verify(pix).criarRecorrencia(eq(condominio.getId()), enviada.capture());
		NovaRecorrencia rec = enviada.getValue();
		assertEquals(555L, rec.idLocation());
		assertEquals("12345678909", rec.cpfDevedor());
		assertEquals("COND" + condominio.getId() + "-UN101", rec.contrato());
		assertEquals("Taxa condominial 101", rec.objeto());
		// A taxa do condomínio (1000), não o valor da última cobrança da unidade (850).
		assertEquals(0, new BigDecimal("1000.00").compareTo(rec.valorMinimoRecebedor()));
		assertEquals(true, rec.dataInicial().isAfter(LocalDate.now().plusDays(10)));
		assertEquals(10, rec.dataInicial().getDayOfMonth());
	}

	@Test
	void segundoPedidoDevolveAMesmaAutorizacaoSemChamarOBanco() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.situacao").value("CRIADA"));

		verify(pix, times(1)).criarLocation(any());
		verify(pix, times(1)).criarRecorrencia(any(), any());
		assertEquals(1, autorizacaoRepository.count());
	}

	@Test
	void unidadeForaDaListaLiberadaNaoEscreveNadaNoBanco() throws Exception {
		mockMvc.perform(post(url(unidade102)).with(morador("morador102@teste.com")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.erros[0].mensagem").value(containsString("não está disponível")));

		verify(pix, never()).criarLocation(any());
		verify(pix, never()).criarRecorrencia(any(), any());
		assertEquals(0, autorizacaoRepository.count());
	}

	@Test
	void moradorNaoAtivaAUnidadeDosOutros() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador102@teste.com")))
				.andExpect(status().isForbidden());
		verify(pix, never()).criarLocation(any());
	}

	@Test
	void sindicoNaoAtivaEmNomeDoMorador() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(sindico(condominio.getId())))
				.andExpect(status().isForbidden());
		verify(pix, never()).criarLocation(any());
	}

	@Test
	void cadastroSemCpfNaoAtiva() throws Exception {
		Pessoa pessoa = pessoaRepository.findByEmailIgnoreCase("morador101@teste.com").get(0);
		pessoa.setCpf(null);
		pessoaRepository.save(pessoa);

		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.erros[0].mensagem").value(containsString("CPF")));
		verify(pix, never()).criarLocation(any());
	}

	@Test
	void unidadeSemCobrancaDeReferenciaNaoAtiva() throws Exception {
		cobrancaRepository.deleteAll();
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isConflict());
		verify(pix, never()).criarLocation(any());
	}

	@Test
	void condominioSemTaxaCadastradaNaoAtiva() throws Exception {
		condominio.setValorTaxaCondominial(null);
		condominioRepository.save(condominio);
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.erros[0].mensagem", containsString("taxa condominial")));
		verify(pix, never()).criarLocation(any());
	}

	@Test
	void aumentoDaTaxaDepoisDaAdesaoAprovadaAparaceParaOMoradorEParaAGestao() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		var autorizacao = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade101.getId()).orElseThrow();
		autorizacao.setSituacao(SituacaoPixAutomaticoEnum.APROVADA);
		autorizacaoRepository.save(autorizacao);

		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(jsonPath("$.taxaAcimaDoMinimo").value(false));

		// Assembleia aprova 1000 → 1100: o mínimo da autorização fica, o aviso acende.
		condominio.setValorTaxaCondominial(1100.0);
		condominioRepository.save(condominio);
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(jsonPath("$.valorMinimoRecebedor").value(1000.0))
				.andExpect(jsonPath("$.valorTaxaCondominialAtual").value(1100.0))
				.andExpect(jsonPath("$.taxaAcimaDoMinimo").value(true));
		mockMvc.perform(get("/pix-automatico").with(sindico(condominio.getId())))
				.andExpect(jsonPath("$[0].taxaAcimaDoMinimo").value(true));
	}

	// ------------------------------------------------------------------ ver, listar, cancelar

	@Test
	void sindicoVeASituacaoDeTodasAsUnidades() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());

		mockMvc.perform(get("/pix-automatico").with(sindico(condominio.getId())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].rotuloDaUnidade").value("101"))
				.andExpect(jsonPath("$[0].situacao").value("CRIADA"));
		mockMvc.perform(get(url(unidade101)).with(sindico(condominio.getId())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.podeCancelar").value(true));
	}

	@Test
	void moradorNaoVeOPixAutomaticoDosOutros() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());

		mockMvc.perform(get(url(unidade101)).with(morador("morador102@teste.com"))).andExpect(status().isForbidden());
		mockMvc.perform(get("/pix-automatico").with(morador("morador102@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void unidadeQueNuncaPediuDa404() throws Exception {
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isNotFound());
	}

	@Test
	void moradorCancelaEOBancoRecebeOCancelamento() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());

		mockMvc.perform(delete(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.situacao").value("CANCELADA"))
				.andExpect(jsonPath("$.pixCopiaECola").doesNotExist())
				.andExpect(jsonPath("$.podeCancelar").value(false));
		verify(pix).cancelarRecorrencia(condominio.getId(), "RRTESTE101");

		mockMvc.perform(delete(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isConflict());
	}

	@Test
	void depoisDeCanceladaPodeAtivarDeNovo() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		mockMvc.perform(delete(url(unidade101)).with(sindico(condominio.getId()))).andExpect(status().isOk());

		when(pix.criarRecorrencia(any(), any())).thenReturn("RRTESTE101B");
		when(pix.consultarRecorrencia(any(), eq("RRTESTE101B")))
				.thenReturn(new InterRecorrencia("RRTESTE101B", "CRIADA", new InterRecorrencia.DadosQr("JORNADA_2", "novo")));
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.pixCopiaECola").value("novo"));
		assertEquals(2, autorizacaoRepository.count());
	}

	// ------------------------------------------------------------------ acompanhamento

	@Test
	void acompanhamentoAtualizaASituacaoQueOBancoInforma() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		when(pix.consultarRecorrencia(anyLong(), anyString()))
				.thenReturn(new InterRecorrencia("RRTESTE101", "APROVADA", null));

		SecurityContextHolder.clearContext();
		assertEquals(1, pixAutomaticoService.acompanhar());
		assertEquals(SituacaoPixAutomaticoEnum.APROVADA,
				autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade101.getId()).orElseThrow().getSituacao());
		assertEquals(0, pixAutomaticoService.acompanhar());
	}

	@Test
	void consultaComQrNaTelaMostraAAprovacaoNaHora() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		when(pix.consultarRecorrencia(anyLong(), anyString()))
				.thenReturn(new InterRecorrencia("RRTESTE101", "APROVADA", null));

		// Logo depois de ativar, ainda dentro do intervalo mínimo: lê só o gravado.
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.situacao").value("CRIADA"));
		verify(pix, times(1)).consultarRecorrencia(anyLong(), anyString());

		// Passado o intervalo, a consulta pergunta ao banco e já grava a aprovação.
		envelhecerUltimaConsulta(unidade101);
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.situacao").value("APROVADA"))
				.andExpect(jsonPath("$.pixCopiaECola").doesNotExist());
		verify(pix, times(2)).consultarRecorrencia(anyLong(), anyString());
		assertEquals(SituacaoPixAutomaticoEnum.APROVADA,
				autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade101.getId()).orElseThrow().getSituacao());

		// Aprovada, não reconsulta mais a cada abertura da tela (isso é com o acompanhamento).
		envelhecerUltimaConsulta(unidade101);
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		verify(pix, times(2)).consultarRecorrencia(anyLong(), anyString());
	}

	@Test
	void falhaDoBancoNaConsultaDevolveOGravado() throws Exception {
		mockMvc.perform(post(url(unidade101)).with(morador("morador101@teste.com"))).andExpect(status().isOk());
		when(pix.consultarRecorrencia(anyLong(), anyString())).thenThrow(new IllegalStateException("fora do ar"));

		envelhecerUltimaConsulta(unidade101);
		mockMvc.perform(get(url(unidade101)).with(morador("morador101@teste.com")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.situacao").value("CRIADA"))
				.andExpect(jsonPath("$.pixCopiaECola").value(COPIA_E_COLA));
	}

	private void envelhecerUltimaConsulta(Unidade unidade) {
		var a = autorizacaoRepository.findFirstByUnidadeIdOrderByIdDesc(unidade.getId()).orElseThrow();
		a.setDataUltimaConsultaBanco(java.time.LocalDateTime.now().minusMinutes(1));
		autorizacaoRepository.save(a);
	}

	// ------------------------------------------------------------------ apoio

	private static String url(Unidade unidade) {
		return "/unidade/" + unidade.getId() + "/pix-automatico";
	}

	private RequestPostProcessor morador(String email) {
		return autenticado(Jwt.withTokenValue("teste").header("alg", "none").subject(email)
				.claim("tipoPerfil", "MORADOR").claim("papeis", List.of("MORADOR"))
				.claim("condominio", condominio.getId()).build());
	}

	private RequestPostProcessor sindico(long idCondominio) {
		return autenticado(Jwt.withTokenValue("teste").header("alg", "none").subject("sindico@teste.com")
				.claim("tipoPerfil", "SINDICO").claim("papeis", List.of("SINDICO"))
				.claim("condominio", idCondominio).build());
	}

	private static RequestPostProcessor autenticado(Jwt token) {
		JwtAuthenticationToken autenticacao = new JwtAuthenticationToken(token,
				List.of(new SimpleGrantedAuthority("COBRANCA_LER")));
		return request -> {
			SecurityContextHolder.getContext().setAuthentication(autenticacao);
			return request;
		};
	}

	private Condominio novoCondominio() {
		Condominio novo = new Condominio();
		novo.setEndereco(enderecoRepository.save(new Endereco()));
		novo.setPossuiTaxaExtra(false);
		novo.setValorTaxaCondominial(1000.0);
		return condominioRepository.save(novo);
	}

	private Unidade unidade(Condominio dono, String numero) {
		Unidade unidade = new Unidade();
		unidade.setCondominio(dono);
		unidade.setBloco("");
		unidade.setNumero(numero);
		return unidadeRepository.save(unidade);
	}

	private void morador(String email, Unidade unidade, String cpf) {
		Pessoa pessoa = new Pessoa();
		pessoa.setNomeCompleto("Morador " + unidade.getNumero());
		pessoa.setEmail(email);
		pessoa.setCpf(cpf);
		pessoa.setCondominio(unidade.getCondominio());
		pessoa.setUnidade(unidade);
		pessoaRepository.save(pessoa);
	}

	private void cobranca(Unidade unidade, String codigo, LocalDate vencimento, Double valor) {
		CobrancaOrdinaria cobranca = new CobrancaOrdinaria();
		cobranca.setUnidade(unidade);
		cobranca.setCompetencia(vencimento.withDayOfMonth(1));
		cobranca.setDataVencimento(vencimento);
		cobranca.setCodigoSolicitacao(codigo);
		cobranca.setValor(valor);
		cobrancaRepository.save(cobranca);
	}

}
