package br.com.gestaocondial.autogestao.banking;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Sondagem <b>SOMENTE LEITURA</b> do Pix Automático na conta Inter de PRODUÇÃO. Só pede token e faz
 * {@code GET}: qualquer outro método é recusado antes de sair daqui. Não imprime dados de pagadores —
 * só status HTTP, contagens e nomes de campos. Opt-in:
 *
 * <pre>INTER_PIX_PRODUCAO_LEITURA_DIR=./credenciais-inter ./mvnw test -Dtest=InterPixAutomaticoProducaoLeituraSmokeTest</pre>
 */
@EnabledIfEnvironmentVariable(named = "INTER_PIX_PRODUCAO_LEITURA_DIR", matches = ".+")
class InterPixAutomaticoProducaoLeituraSmokeTest {

	private static final String HOST = "cdpj.partners.bancointer.com.br";

	private static final List<String> ESCOPOS_CANDIDATOS = List.of("rec.read", "rec.write", "cobr.read", "cobr.write",
			"payloadlocationrec.read", "payloadlocationrec.write", "solicrec.read", "solicrec.write", "webhook.read",
			"webhook.write");

	private static final DateTimeFormatter RFC3339 = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

	private HttpClient http;

	private CredencialInter credencial;

	@Test
	void sondaSoLeitura() throws Exception {
		Long id = Long.valueOf(System.getenv().getOrDefault("INTER_PIX_PRODUCAO_ID", "1"));
		InterProperties props = new InterProperties("https://" + HOST, System.getenv("INTER_PIX_PRODUCAO_LEITURA_DIR"),
				"", null, null);
		credencial = new CredenciaisInterProvider(props).buscar(id).orElseThrow();
		http = HttpClient.newBuilder().sslContext(InterSslContexts.criar(credencial))
				.connectTimeout(Duration.ofSeconds(15)).build();

		// Token: primeiro tudo; se recusar, um a um (pausa por causa do limite de chamadas do token).
		String token = pedirToken(String.join(" ", ESCOPOS_CANDIDATOS));
		if (token == null) {
			StringBuilder aceitos = new StringBuilder();
			for (String escopo : ESCOPOS_CANDIDATOS) {
				Thread.sleep(15_000);
				if (pedirToken(escopo) != null) {
					aceitos.append(escopo).append(' ');
				}
			}
			System.out.println("PRODUCAO escopos aceitos: [" + aceitos.toString().trim() + "]");
			if (aceitos.isEmpty()) {
				return;
			}
			Thread.sleep(15_000);
			token = pedirToken(aceitos.toString().trim());
		}
		if (token == null) {
			return;
		}

		OffsetDateTime agora = OffsetDateTime.now(ZoneOffset.UTC);
		String periodo = "inicio=" + q(agora.minusDays(90).format(RFC3339)) + "&fim=" + q(agora.format(RFC3339));
		for (String caminho : List.of("/pix/v2/rec?" + periodo, "/pix/v2/cobr?" + periodo,
				"/pix/v2/locrec?" + periodo, "/pix/v2/solicrec?" + periodo, "/pix/v2/webhookrec")) {
			get(token, caminho);
		}
	}

	private String pedirToken(String escopos) throws IOException, InterruptedException {
		URI uri = URI.create("https://" + HOST + "/oauth/v2/token");
		conferir(uri, "POST-TOKEN");
		String form = "client_id=" + q(credencial.clientId()) + "&client_secret=" + q(credencial.clientSecret())
				+ "&grant_type=client_credentials&scope=" + q(escopos);
		HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
		System.out.println("PRODUCAO token scope=[" + escopos + "] -> HTTP " + r.statusCode()
				+ (r.statusCode() == 200 ? " concedidos=[" + valor(r.body(), "scope") + "]"
						: " erro=" + resumoDeErro(r.body())));
		return r.statusCode() == 200 ? valor(r.body(), "access_token") : null;
	}

	private void get(String token, String caminho) throws IOException, InterruptedException {
		URI uri = URI.create("https://" + HOST + caminho);
		conferir(uri, "GET");
		HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + token).header("Accept", "application/json").GET().build(),
				HttpResponse.BodyHandlers.ofString());
		String corpo = r.body() == null ? "" : r.body();
		System.out.println("PRODUCAO GET " + caminho.replaceAll("\\?.*", "") + " -> HTTP " + r.statusCode()
				+ (r.statusCode() < 300 ? " campos=" + nomesDeCampos(corpo) + " itens~" + contar(corpo)
						: " erro=" + resumoDeErro(corpo)));
	}

	/** Só token (POST de autenticação) e GET; só o host de produção previsto. */
	private static void conferir(URI uri, String tipo) {
		if (!"https".equals(uri.getScheme()) || !HOST.equals(uri.getHost())
				|| !(tipo.equals("GET") || (tipo.equals("POST-TOKEN") && uri.getPath().equals("/oauth/v2/token")))) {
			throw new IllegalStateException("Chamada recusada pela sondagem somente leitura: " + tipo + " " + uri);
		}
	}

	/** Nomes de campos JSON, sem valores (nada de dado de pagador). */
	private static Set<String> nomesDeCampos(String json) {
		Set<String> nomes = new TreeSet<>();
		Matcher m = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:").matcher(json);
		while (m.find()) {
			nomes.add(m.group(1));
		}
		return nomes;
	}

	private static int contar(String json) {
		Matcher m = Pattern.compile("\"(idRec|txid|id)\"\\s*:").matcher(json);
		int n = 0;
		while (m.find()) {
			n++;
		}
		return n;
	}

	/** Só os campos de erro do padrão Bacen/Inter (title, detail, status, nomes de violação). */
	private static String resumoDeErro(String corpo) {
		if (corpo == null || corpo.isBlank()) {
			return "(vazio)";
		}
		StringBuilder s = new StringBuilder();
		for (String campo : List.of("title", "detail", "status", "error", "error_description", "type")) {
			String v = valor(corpo, campo);
			if (v != null) {
				s.append(campo).append('=').append(v).append("; ");
			}
		}
		return s.isEmpty() ? "(sem campos de erro; " + corpo.length() + " bytes)" : s.toString();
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

	private static String q(String valor) {
		return URLEncoder.encode(valor, StandardCharsets.UTF_8);
	}

}
