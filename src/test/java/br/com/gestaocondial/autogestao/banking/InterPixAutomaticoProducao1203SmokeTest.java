package br.com.gestaocondial.autogestao.banking;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Teste de ESCRITA do Pix Automático (Jornada 2) na conta Inter de PRODUÇÃO, autorizado pelo dono
 * <b>só para o apartamento 1203</b>. Nunca cria cobrança ({@code /pix/v2/cobr}): só location,
 * recorrência, leitura e cancelamento. Uma recorrência só vale depois de aprovada pelo pagador no app
 * dele, e mesmo aprovada nada é debitado sem cobrança.
 *
 * <p>Travas: só o host de produção previsto; só os métodos/caminhos abaixo; o CPF do devedor tem de
 * bater com o hash SHA-256 guardado em {@code devedor-1203.sha256} na pasta de credenciais (fora do Git);
 * o contrato tem de começar por {@code 1203-}.</p>
 *
 * <pre>
 * # criar (imprime idRec e o copia-e-cola)
 * INTER_PIX_1203_DIR=./credenciais-inter INTER_PIX_1203_ACAO=CRIAR \
 *   INTER_PIX_1203_CPF=... INTER_PIX_1203_NOME="..." ./mvnw test -Dtest=InterPixAutomaticoProducao1203SmokeTest
 * # ler / cancelar
 * INTER_PIX_1203_DIR=./credenciais-inter INTER_PIX_1203_ACAO=LER|CANCELAR INTER_PIX_1203_IDREC=... ./mvnw test ...
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "INTER_PIX_1203_DIR", matches = ".+")
class InterPixAutomaticoProducao1203SmokeTest {

	private static final String HOST = "cdpj.partners.bancointer.com.br";

	private static final String CONTRATO = "1203-TESTE";

	private static final String ESCOPOS = "rec.read rec.write payloadlocationrec.read payloadlocationrec.write";

	private HttpClient http;

	private CredencialInter credencial;

	@Test
	void executa() throws Exception {
		InterProperties props = new InterProperties("https://" + HOST, System.getenv("INTER_PIX_1203_DIR"), ESCOPOS,
				null, null);
		Long id = Long.valueOf(System.getenv().getOrDefault("INTER_PIX_1203_ID_CONDOMINIO", "1"));
		credencial = new CredenciaisInterProvider(props).buscar(id).orElseThrow();
		http = HttpClient.newBuilder().sslContext(InterSslContexts.criar(credencial))
				.connectTimeout(Duration.ofSeconds(15)).build();
		String acao = System.getenv().getOrDefault("INTER_PIX_1203_ACAO", "");
		String token = token();
		assertNotNull(token, "token não concedido");

		switch (acao) {
		case "CRIAR" -> criar(token);
		case "LER" -> chamar(token, "GET", "/pix/v2/rec/" + idRec(), null);
		case "CANCELAR" -> {
			chamar(token, "PATCH", "/pix/v2/rec/" + idRec(), "{\"status\":\"CANCELADA\"}");
			chamar(token, "GET", "/pix/v2/rec/" + idRec(), null);
		}
		default -> throw new IllegalArgumentException("INTER_PIX_1203_ACAO deve ser CRIAR, LER ou CANCELAR");
		}
	}

	private void criar(String token) throws Exception {
		String cpf = System.getenv().getOrDefault("INTER_PIX_1203_CPF", "").replaceAll("\\D", "");
		String nome = System.getenv().getOrDefault("INTER_PIX_1203_NOME", "").trim();
		// O hash do CPF permitido fica fora do Git (hash de CPF é reversível por força bruta):
		// <INTER_PIX_1203_DIR>/<id>/devedor-1203.sha256
		Path arquivoDoHash = Path.of(System.getenv("INTER_PIX_1203_DIR"),
				System.getenv().getOrDefault("INTER_PIX_1203_ID_CONDOMINIO", "1"), "devedor-1203.sha256");
		String hashPermitido = Files.isRegularFile(arquivoDoHash) ? Files.readString(arquivoDoHash).trim() : "";
		if (hashPermitido.isEmpty() || !hashPermitido.equals(sha256(cpf)) || nome.isEmpty()) {
			throw new IllegalStateException("Devedor recusado: só o titular do apto 1203 é permitido.");
		}
		// Reaproveita uma location já criada (INTER_PIX_1203_IDLOC), para não deixar sobras.
		String idLoc = System.getenv("INTER_PIX_1203_IDLOC");
		if (idLoc == null || !idLoc.matches("\\d+")) {
			Resposta loc = chamar(token, "POST", "/pix/v2/locrec", null);
			idLoc = valor(loc.corpo(), "id");
		}
		assertNotNull(idLoc, "locrec sem id");

		String corpo = """
				{
				  "vinculo": {
				    "objeto": "Taxa condominial apto 1203",
				    "contrato": "%s",
				    "devedor": { "cpf": "%s", "nome": "%s" }
				  },
				  "calendario": { "dataInicial": "2027-01-10", "periodicidade": "MENSAL" },
				  "valor": { "valorRec": "1000.00" },
				  "politicaRetentativa": "PERMITE_3R_7D",
				  "loc": %s
				}""".formatted(CONTRATO, cpf, nome.replace("\"", ""), idLoc);
		Resposta rec = chamar(token, "POST", "/pix/v2/rec", corpo);
		String idRec = valor(rec.corpo(), "idRec");
		System.out.println("PIX1203 idLoc=" + idLoc + " idRec=" + idRec);
		if (idRec != null) {
			Resposta detalhe = chamar(token, "GET", "/pix/v2/rec/" + idRec, null);
			System.out.println("PIX1203 copiaECola=" + valor(detalhe.corpo(), "pixCopiaECola"));
		}
	}

	private String idRec() {
		String id = System.getenv("INTER_PIX_1203_IDREC");
		if (id == null || !id.matches("[A-Za-z0-9]{1,64}")) {
			throw new IllegalArgumentException("INTER_PIX_1203_IDREC inválido");
		}
		return id;
	}

	private String token() throws IOException, InterruptedException {
		URI uri = URI.create("https://" + HOST + "/oauth/v2/token");
		conferir("POST", uri);
		String form = "client_id=" + q(credencial.clientId()) + "&client_secret=" + q(credencial.clientSecret())
				+ "&grant_type=client_credentials&scope=" + q(ESCOPOS);
		HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
		System.out.println("PIX1203 token -> HTTP " + r.statusCode());
		return r.statusCode() == 200 ? valor(r.body(), "access_token") : null;
	}

	private Resposta chamar(String token, String metodo, String caminho, String corpo)
			throws IOException, InterruptedException {
		URI uri = URI.create("https://" + HOST + caminho);
		conferir(metodo, uri);
		if ("PATCH".equals(metodo) && !corpo.contains("\"CANCELADA\"")) {
			throw new IllegalStateException("PATCH só para cancelar");
		}
		HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + token).header("Accept", "application/json");
		if (corpo == null) {
			b.method(metodo, "POST".equals(metodo) ? HttpRequest.BodyPublishers.ofString("")
					: HttpRequest.BodyPublishers.noBody());
		} else {
			b.header("Content-Type", "application/json").method(metodo, HttpRequest.BodyPublishers.ofString(corpo));
		}
		HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
		System.out.println("PIX1203 " + metodo + " " + caminho + " -> HTTP " + r.statusCode() + "\n"
				+ mascarar(r.body()) + "\n----");
		return new Resposta(r.statusCode(), r.body());
	}

	/** Só token, POST locrec/rec, GET rec/{id}, PATCH rec/{id}. Nada de cobr. */
	private static void conferir(String metodo, URI uri) {
		String p = uri.getPath();
		boolean ok = "https".equals(uri.getScheme()) && HOST.equals(uri.getHost()) && switch (metodo) {
		case "POST" -> p.equals("/oauth/v2/token") || p.equals("/pix/v2/locrec") || p.equals("/pix/v2/rec");
		case "GET", "PATCH" -> p.matches("/pix/v2/rec/[A-Za-z0-9]+");
		default -> false;
		};
		if (!ok) {
			throw new IllegalStateException("Chamada recusada: " + metodo + " " + uri);
		}
	}

	/** Mascara token e dados do devedor ao imprimir. */
	private static String mascarar(String corpo) {
		if (corpo == null) {
			return "";
		}
		return corpo.replaceAll("(\"(?:access_token|cpf|cnpj|nome)\"\\s*:\\s*\")[^\"]*\"", "$1***\"");
	}

	private static String valor(String json, String nome) {
		if (json == null) {
			return null;
		}
		Matcher m = Pattern.compile("\"" + Pattern.quote(nome) + "\"\\s*:\\s*(\"([^\"]*)\"|(-?\\d+))").matcher(json);
		if (!m.find()) {
			return null;
		}
		return m.group(2) != null ? m.group(2) : m.group(3);
	}

	private static String sha256(String texto) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8)));
	}

	private static String q(String valor) {
		return URLEncoder.encode(valor, StandardCharsets.UTF_8);
	}

	private record Resposta(int status, String corpo) {
	}

}
