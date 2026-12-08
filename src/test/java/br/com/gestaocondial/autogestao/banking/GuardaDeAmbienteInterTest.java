package br.com.gestaocondial.autogestao.banking;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import br.com.gestaocondial.autogestao.banking.GuardaDeAmbienteInter.AmbienteInterProibidoException;
import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;

/**
 * Os certificados usados aqui são autoassinados e gerados só para o teste
 * ({@code src/test/resources/inter/guarda}): um com emissor "UAT Partners CDPJ ..." e outro sem.
 */
class GuardaDeAmbienteInterTest {

	private static final String SANDBOX = "https://cdpj-sandbox.partners.uatinter.co";

	private static final String PRODUCAO = "https://cdpj.partners.bancointer.com.br";

	@TempDir
	Path diretorio;

	// ------------------------------------------------------------------ subida

	@Test
	void producaoSemListaDeUnidadesNaoSobe() {
		var excecao = assertThrows(AmbienteInterProibidoException.class,
				() -> guarda(PRODUCAO, true, List.of()).verificar());
		assertTrue(excecao.getMessage().contains("unidades-liberadas"));
		// "unidades-liberadas=" vazio pode chegar como [""]
		assertThrows(AmbienteInterProibidoException.class, () -> guarda(PRODUCAO, true, List.of(" ")).verificar());
	}

	@Test
	void producaoComListaDeUnidadesSobe() {
		assertDoesNotThrow(() -> guarda(PRODUCAO, true, List.of("1:1203")).verificar());
	}

	@Test
	void hostDesconhecidoOuParecidoERecusado() {
		assertThrows(AmbienteInterProibidoException.class,
				() -> guarda("https://cdpj-sandbox.partners.uatinter.co.evil.com", true, List.of("1203")).verificar());
		assertThrows(AmbienteInterProibidoException.class,
				() -> guarda("http://cdpj-sandbox.partners.uatinter.co", true, List.of()).verificar());
		assertThrows(AmbienteInterProibidoException.class,
				() -> guarda("https://cdpj.partners.bancointer.com.br.evil.com", true, List.of("1203")).verificar());
		assertThrows(AmbienteInterProibidoException.class, () -> guarda(null, true, List.of()).verificar());
	}

	@Test
	void sandboxComCertificadoDeProducaoERecusado() throws IOException {
		copiar("sandbox.crt", "1");
		copiar("producao.crt", "2");
		var excecao = assertThrows(AmbienteInterProibidoException.class,
				() -> guarda(SANDBOX, true, List.of()).verificar());
		assertTrue(excecao.getMessage().contains("não é de homologação"));
	}

	@Test
	void sandboxComCertificadoDeHomologacaoEAceito() throws IOException {
		copiar("sandbox.crt", "1");
		assertDoesNotThrow(() -> guarda(SANDBOX, true, List.of()).verificar());
		assertDoesNotThrow(() -> guarda(SANDBOX + "/", true, List.of()).verificar());
	}

	@Test
	void flagDesligadaNaoVerificaNadaNaSubida() throws IOException {
		copiar("producao.crt", "1");
		assertDoesNotThrow(() -> guarda(PRODUCAO, false, List.of()).verificar());
	}

	// ------------------------------------------------------------------ escrita por unidade

	@Test
	void emProducaoSoAUnidadeLiberadaEscreve() {
		var guarda = guarda(PRODUCAO, true, List.of("1:1203"));
		assertDoesNotThrow(() -> guarda.exigirUnidadeLiberada(unidade(1L, "", "1203")));
		assertThrows(PixAutomaticoIndisponivelException.class,
				() -> guarda.exigirUnidadeLiberada(unidade(1L, "", "1204")));
		// mesmo número, outro condomínio
		assertThrows(PixAutomaticoIndisponivelException.class,
				() -> guarda.exigirUnidadeLiberada(unidade(2L, "", "1203")));
		// mesmo número, com bloco
		assertThrows(PixAutomaticoIndisponivelException.class,
				() -> guarda.exigirUnidadeLiberada(unidade(1L, "A", "1203")));
	}

	@Test
	void noSandboxQualquerUnidadeEscreve() {
		assertDoesNotThrow(() -> guarda(SANDBOX, true, List.of()).exigirUnidadeLiberada(unidade(7L, "", "101")));
	}

	@Test
	void comAFlagDesligadaNenhumaUnidadeEscreve() {
		assertThrows(PixAutomaticoIndisponivelException.class,
				() -> guarda(PRODUCAO, false, List.of("1:1203")).exigirUnidadeLiberada(unidade(1L, "", "1203")));
	}

	@Test
	void formatosDaLista() {
		assertTrue(GuardaDeAmbienteInter.unidadeLiberada(unidade(5L, "", "1203"), List.of("1203")));
		assertTrue(GuardaDeAmbienteInter.unidadeLiberada(unidade(5L, "B", "12"), List.of("5:b/12")));
		assertFalse(GuardaDeAmbienteInter.unidadeLiberada(unidade(5L, "B", "12"), List.of("5:12")));
		assertFalse(GuardaDeAmbienteInter.unidadeLiberada(unidade(5L, "", "12"), List.of("")));
	}

	@Test
	void escoposDeEscritaSoEntramComAFlagLigada() {
		String leitura = "boleto-cobranca.read extrato.read rec.read";
		var desligado = new InterProperties(PRODUCAO, "x", leitura,
				new InterProperties.PixAutomatico(false, "rec.write", List.of(), 7), null);
		var ligado = new InterProperties(SANDBOX, "x", leitura,
				new InterProperties.PixAutomatico(true, "rec.write", List.of(), 7), null);
		assertEquals(leitura, desligado.escoposDoToken());
		assertEquals(leitura + " rec.write", ligado.escoposDoToken());
		assertEquals(leitura, new InterProperties(PRODUCAO, "x", leitura, null, null).escoposDoToken());
	}

	private GuardaDeAmbienteInter guarda(String urlBase, boolean habilitado, List<String> liberadas) {
		return new GuardaDeAmbienteInter(new InterProperties(urlBase, diretorio.toString(), "rec.read",
				new InterProperties.PixAutomatico(habilitado, "rec.write", liberadas, 7), null));
	}

	private static Unidade unidade(Long idCondominio, String bloco, String numero) {
		Condominio condominio = new Condominio();
		condominio.setId(idCondominio);
		Unidade unidade = new Unidade();
		unidade.setCondominio(condominio);
		unidade.setBloco(bloco);
		unidade.setNumero(numero);
		return unidade;
	}

	private void copiar(String fixture, String idCondominio) throws IOException {
		Path pasta = Files.createDirectories(diretorio.resolve(idCondominio));
		try (InputStream entrada = getClass().getResourceAsStream("/inter/guarda/" + fixture)) {
			Files.copy(entrada, pasta.resolve("certificado.crt"));
		}
	}

}
