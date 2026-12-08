package br.com.gestaocondial.autogestao.banking;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Sondagem do Pix Automático (Jornada 2) no <b>sandbox</b> do Banco Inter — nunca em produção. Só
 * roda com {@code INTER_PIX_SANDBOX_DIR} apontando para uma pasta de credenciais de HOMOLOGAÇÃO no
 * layout de {@link CredenciaisInterProvider} (id do condomínio em {@code INTER_PIX_SANDBOX_ID}, padrão
 * 1):
 *
 * <pre>INTER_PIX_SANDBOX_DIR=./credenciais-inter-hml ./mvnw test -Dtest=InterPixAutomaticoSandboxSmokeTest</pre>
 *
 * Antes de qualquer chamada, a {@link GuardaDeAmbienteInter} confere a pasta (só certificados da CA de
 * homologação) e, antes de CADA requisição, o host é conferido de novo. O token nunca é impresso; as
 * respostas são impressas com campos de token mascarados.
 */
@EnabledIfEnvironmentVariable(named = "INTER_PIX_SANDBOX_DIR", matches = ".+")
class InterPixAutomaticoSandboxSmokeTest {

	private static final String URL_BASE = "https://" + GuardaDeAmbienteInter.HOST_SANDBOX;

	private static final List<String> ESCOPOS_CANDIDATOS = List.of("rec.read", "rec.write", "cobr.read", "cobr.write",
			"payloadlocationrec.read", "payloadlocationrec.write", "solicrec.read", "solicrec.write", "webhook.read",
			"webhook.write");

	private static final DateTimeFormatter RFC3339 = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

	private HttpClient http;

	private CredencialInter credencial;

	@Test
	void sondaOPixAutomaticoNoSandbox() throws Exception {
		String diretorio = System.getenv("INTER_PIX_SANDBOX_DIR");
		Long id = Long.valueOf(System.getenv().getOrDefault("INTER_PIX_SANDBOX_ID", "1"));
		InterProperties props = new InterProperties(URL_BASE, diretorio, "", new InterProperties.PixAutomatico(true, "", List.of(), 7), null);
		new GuardaDeAmbienteInter(props).verificar();
		credencial = new CredenciaisInterProvider(props).buscar(id).orElseThrow();
		http = HttpClient.newBuilder().sslContext(InterSslContexts.criar(credencial))
				.connectTimeout(Duration.ofSeconds(15)).build();

		// (a) escopos: todos de uma vez; se o conjunto for recusado, um a um.
		List<String> aceitos = new ArrayList<>();
		String tudo = String.join(" ", ESCOPOS_CANDIDATOS);
		String token = pedirToken(tudo);
		if (token != null) {
			aceitos.addAll(ESCOPOS_CANDIDATOS);
		} else {
			for (String escopo : ESCOPOS_CANDIDATOS) {
				Thread.sleep(1500);
				if (pedirToken(escopo) != null) {
					aceitos.add(escopo);
				}
			}
			Thread.sleep(1500);
			token = aceitos.isEmpty() ? null : pedirToken(String.join(" ", aceitos));
		}
		System.out.println("SANDBOX escopos aceitos: " + aceitos);
		assertNotNull(token, "nenhum escopo do Pix Automático aceito no sandbox");

		OffsetDateTime agora = OffsetDateTime.now(ZoneOffset.UTC);
		String inicio = agora.minusDays(30).format(RFC3339);
		String fim = agora.plusDays(1).format(RFC3339);

		// (b) listar recorrências
		chamar(token, "GET", "/pix/v2/rec?inicio=" + q(inicio) + "&fim=" + q(fim), null);

		// (c) location de recorrência
		Resposta loc = chamar(token, "POST", "/pix/v2/locrec", "{}");
		String idLoc = campo(loc.corpo(), "id");

		// (d) criar a recorrência (Jornada 2: só o QR da recorrência)
		String dataInicial = LocalDate.now().plusMonths(1).withDayOfMonth(10).toString();
		String corpoRec = """
				{
				  "vinculo": {
				    "objeto": "Taxa condominial - teste HML",
				    "contrato": "TESTE-HML-UN101",
				    "devedor": { "cpf": "12345678909", "nome": "Devedor Teste HML" }
				  },
				  "calendario": { "dataInicial": "%s", "periodicidade": "MENSAL" },
				  "valor": { "valorMinimoRecebedor": "10.00" },
				  "politicaRetentativa": "PERMITE_3R_7D"%s
				}""".formatted(dataInicial, idLoc != null ? ",\n  \"loc\": " + idLoc : "");
		Resposta rec = chamar(token, "POST", "/pix/v2/rec", corpoRec);
		String idRec = campo(rec.corpo(), "idRec");

		if (idRec != null) {
			// (e) detalhe: copia-e-cola / dadosQR
			chamar(token, "GET", "/pix/v2/rec/" + idRec, null);
			// (f) cancelar
			chamar(token, "PATCH", "/pix/v2/rec/" + idRec, "{ \"status\": \"CANCELADA\" }");
			chamar(token, "GET", "/pix/v2/rec/" + idRec, null);
		}
		if (idLoc != null) {
			chamar(token, "GET", "/pix/v2/locrec/" + idLoc, null);
		}

		// (g) cobranças recorrentes: só para ver se responde
		chamar(token, "GET", "/pix/v2/cobr?inicio=" + q(inicio) + "&fim=" + q(fim), null);
		// variações de path, para registro
		chamar(token, "GET", "/pix/v2/solicrec?inicio=" + q(inicio) + "&fim=" + q(fim), null);
		chamar(token, "GET", "/pix/v2/webhookrec", null);
	}

	private String pedirToken(String escopos) throws IOException, InterruptedException {
		String form = "client_id=" + q(credencial.clientId()) + "&client_secret=" + q(credencial.clientSecret())
				+ "&grant_type=client_credentials&scope=" + q(escopos);
		URI uri = URI.create(URL_BASE + "/oauth/v2/token");
		conferirHost(uri);
		HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
		String concedidos = campo(r.body(), "scope");
		System.out.println("SANDBOX token scope=[" + escopos + "] -> HTTP " + r.statusCode()
				+ (r.statusCode() == 200 ? " concedidos=[" + concedidos + "]" : " corpo=" + mascarar(r.body())));
		return r.statusCode() == 200 ? campo(r.body(), "access_token") : null;
	}

	private Resposta chamar(String token, String metodo, String caminho, String corpo)
			throws IOException, InterruptedException {
		URI uri = URI.create(URL_BASE + caminho);
		conferirHost(uri);
		HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + token).header("Accept", "application/json");
		if (corpo == null) {
			b.method(metodo, HttpRequest.BodyPublishers.noBody());
		} else {
			b.header("Content-Type", "application/json").method(metodo, HttpRequest.BodyPublishers.ofString(corpo));
		}
		HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
		System.out.println("SANDBOX " + metodo + " " + caminho + " -> HTTP " + r.statusCode() + "\n" + mascarar(r.body())
				+ "\n----");
		return new Resposta(r.statusCode(), r.body());
	}

	/** Trava por requisição: nada sai daqui para um host que não seja o sandbox. */
	private static void conferirHost(URI uri) {
		if (!"https".equals(uri.getScheme()) || !GuardaDeAmbienteInter.HOST_SANDBOX.equals(uri.getHost())) {
			throw new IllegalStateException("Host fora do sandbox: " + uri.getHost());
		}
	}

	private static String mascarar(String corpo) {
		if (corpo == null) {
			return "";
		}
		String s = corpo.replaceAll("(\"(?:access_token|client_secret|refresh_token)\"\\s*:\\s*\")[^\"]*\"", "$1***\"");
		return s.length() > 4000 ? s.substring(0, 4000) + "...(truncado)" : s;
	}

	/** Primeiro valor do campo (string ou número), sem depender de Jackson. */
	private static String campo(String json, String nome) {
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

	private record Resposta(int status, String corpo) {
	}

}
