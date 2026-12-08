package br.com.gestaocondial.autogestao.banking;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import br.com.gestaocondial.autogestao.banking.GuardaDeAmbienteInter.AmbienteInterProibidoException;

/**
 * Os certificados usados aqui são autoassinados e gerados só para o teste
 * ({@code src/test/resources/inter/guarda}): um com emissor "UAT Partners CDPJ ..." e outro sem.
 */
class GuardaDeAmbienteInterTest {

	private static final String SANDBOX = "https://cdpj-sandbox.partners.uatinter.co";

	private static final String PRODUCAO = "https://cdpj.partners.bancointer.com.br";

	@TempDir
	Path diretorio;

	@Test
	void hostDeProducaoERecusado() throws IOException {
		copiar("sandbox.crt", "1");
		var excecao = assertThrows(AmbienteInterProibidoException.class, () -> guarda(PRODUCAO, true).verificar());
		assertTrue(excecao.getMessage().contains("não é o sandbox"));
	}

	@Test
	void hostParecidoComOSandboxERecusado() {
		assertThrows(AmbienteInterProibidoException.class,
				() -> guarda("https://cdpj-sandbox.partners.uatinter.co.evil.com", true).verificar());
		assertThrows(AmbienteInterProibidoException.class,
				() -> guarda("http://cdpj-sandbox.partners.uatinter.co", true).verificar());
		assertThrows(AmbienteInterProibidoException.class, () -> guarda(null, true).verificar());
	}

	@Test
	void certificadoDeProducaoERecusado() throws IOException {
		copiar("sandbox.crt", "1");
		copiar("producao.crt", "2");
		var excecao = assertThrows(AmbienteInterProibidoException.class, () -> guarda(SANDBOX, true).verificar());
		assertTrue(excecao.getMessage().contains("não é de homologação"));
	}

	@Test
	void sandboxComCertificadoDeHomologacaoEAceito() throws IOException {
		copiar("sandbox.crt", "1");
		assertDoesNotThrow(() -> guarda(SANDBOX, true).verificar());
		assertDoesNotThrow(() -> guarda(SANDBOX + "/", true).verificar());
	}

	@Test
	void flagDesligadaNaoVerificaNada() throws IOException {
		copiar("producao.crt", "1");
		assertDoesNotThrow(() -> guarda(PRODUCAO, false).verificar());
	}

	@Test
	void escoposDeEscritaSoEntramComAFlagLigada() {
		String leitura = "boleto-cobranca.read extrato.read rec.read";
		var desligado = new InterProperties(PRODUCAO, "x", leitura,
				new InterProperties.PixAutomatico(false, "rec.write"));
		var ligado = new InterProperties(SANDBOX, "x", leitura, new InterProperties.PixAutomatico(true, "rec.write"));
		assertEquals(leitura, desligado.escoposDoToken());
		assertEquals(leitura + " rec.write", ligado.escoposDoToken());
		assertEquals(leitura, new InterProperties(PRODUCAO, "x", leitura, null).escoposDoToken());
	}

	private GuardaDeAmbienteInter guarda(String urlBase, boolean habilitado) {
		return new GuardaDeAmbienteInter(new InterProperties(urlBase, diretorio.toString(), "rec.read",
				new InterProperties.PixAutomatico(habilitado, "rec.write")));
	}

	private void copiar(String fixture, String idCondominio) throws IOException {
		Path pasta = Files.createDirectories(diretorio.resolve(idCondominio));
		try (InputStream entrada = getClass().getResourceAsStream("/inter/guarda/" + fixture)) {
			Files.copy(entrada, pasta.resolve("certificado.crt"));
		}
	}

}
