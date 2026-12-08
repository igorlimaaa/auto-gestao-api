package br.com.gestaocondial.autogestao.banking;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.stream.Stream;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Trava de ambiente do Pix Automático. Enquanto a integração de escrita (criar recorrência, location,
 * cobrança) estiver em homologação, ligá-la só pode significar falar com o <b>sandbox</b> do Inter.
 * Com {@code banking.inter.pix-automatico.habilitado=true}, a aplicação NÃO sobe se:
 *
 * <ul>
 * <li>o host de {@code banking.inter.url-base} não for exatamente {@value #HOST_SANDBOX}; ou</li>
 * <li>algum certificado ({@code *.crt}) em {@code diretorio-credenciais} não tiver sido emitido pela
 * CA de homologação (emissor contendo {@value #EMISSOR_SANDBOX}) — um certificado de produção
 * esquecido na pasta seria aceito pelo host de produção, nunca pelo sandbox, mas aqui ele não
 * chega nem a ser usado.</li>
 * </ul>
 *
 * Com a flag desligada, nada é verificado: o comportamento de leitura de sempre fica intacto.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuardaDeAmbienteInter implements InitializingBean {

	static final String HOST_SANDBOX = "cdpj-sandbox.partners.uatinter.co";

	static final String EMISSOR_SANDBOX = "UAT Partners CDPJ";

	private final InterProperties propriedades;

	@Override
	public void afterPropertiesSet() {
		verificar();
	}

	void verificar() {
		if (!propriedades.pixAutomaticoHabilitado()) {
			return;
		}
		verificarHost(propriedades.urlBase());
		List<Path> certificados = certificadosEm(propriedades.diretorioCredenciais());
		for (Path certificado : certificados) {
			verificarEmissor(certificado);
		}
		log.warn("Pix Automático HABILITADO contra o sandbox do Inter ({}); {} certificado(s) de homologação conferido(s).",
				HOST_SANDBOX, certificados.size());
	}

	/** Recusa qualquer url-base que não seja https no host exato do sandbox. */
	public static void verificarHost(String urlBase) {
		String host;
		String esquema;
		try {
			URI uri = URI.create(urlBase == null ? "" : urlBase.trim());
			host = uri.getHost();
			esquema = uri.getScheme();
		} catch (IllegalArgumentException e) {
			throw new AmbienteInterProibidoException("banking.inter.url-base inválida: " + urlBase);
		}
		if (!"https".equalsIgnoreCase(esquema) || host == null || !HOST_SANDBOX.equalsIgnoreCase(host)) {
			throw new AmbienteInterProibidoException("Pix Automático está habilitado, mas banking.inter.url-base ("
					+ urlBase + ") não é o sandbox https://" + HOST_SANDBOX
					+ ". Enquanto o Pix Automático estiver em homologação, ele só pode falar com o sandbox.");
		}
	}

	private static List<Path> certificadosEm(String diretorio) {
		Path raiz = Path.of(diretorio == null ? "" : diretorio);
		if (!Files.isDirectory(raiz)) {
			return List.of();
		}
		try (Stream<Path> arquivos = Files.walk(raiz, 2)) {
			return arquivos.filter(Files::isRegularFile)
					.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".crt"))
					.sorted()
					.toList();
		} catch (IOException e) {
			throw new AmbienteInterProibidoException("Não foi possível listar os certificados em " + raiz, e);
		}
	}

	private static void verificarEmissor(Path arquivo) {
		X509Certificate certificado;
		try (InputStream entrada = Files.newInputStream(arquivo)) {
			certificado = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(entrada);
		} catch (IOException | CertificateException e) {
			throw new AmbienteInterProibidoException("Não foi possível ler o certificado " + arquivo, e);
		}
		String emissor = certificado.getIssuerX500Principal().getName();
		if (!emissor.contains(EMISSOR_SANDBOX)) {
			throw new AmbienteInterProibidoException("Pix Automático está habilitado, mas o certificado " + arquivo
					+ " não é de homologação (emissor: " + emissor + "). Só certificados emitidos por \""
					+ EMISSOR_SANDBOX + "\" são aceitos.");
		}
	}

	/** Configuração que apontaria o Pix Automático para fora do sandbox. Impede a subida. */
	public static class AmbienteInterProibidoException extends IllegalStateException {

		public AmbienteInterProibidoException(String mensagem) {
			super(mensagem);
		}

		public AmbienteInterProibidoException(String mensagem, Throwable causa) {
			super(mensagem, causa);
		}

	}

}
