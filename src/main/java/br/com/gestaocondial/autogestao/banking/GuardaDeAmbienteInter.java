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

import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.exception.PixAutomaticoIndisponivelException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Trava de ambiente do Pix Automático — a primeira integração que ESCREVE no Inter (recorrência,
 * location). Com {@code banking.inter.pix-automatico.habilitado=true}:
 *
 * <ul>
 * <li><b>Sandbox</b> ({@value #HOST_SANDBOX}): aceito para qualquer unidade, desde que todo
 * certificado ({@code *.crt}) em {@code diretorio-credenciais} seja da CA de homologação (emissor
 * contendo {@value #EMISSOR_SANDBOX}).</li>
 * <li><b>Produção</b> ({@value #HOST_PRODUCAO}): só sobe com uma lista explícita
 * {@code unidades-liberadas}, e toda escrita para unidade fora dela é recusada
 * ({@link #exigirUnidadeLiberada(Unidade)}, chamado pelo service antes de falar com o banco).</li>
 * <li>Qualquer outro host: a aplicação não sobe.</li>
 * </ul>
 *
 * Com a flag desligada, nada é verificado na subida, e toda escrita é recusada.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuardaDeAmbienteInter implements InitializingBean {

	static final String HOST_SANDBOX = "cdpj-sandbox.partners.uatinter.co";

	static final String HOST_PRODUCAO = "cdpj.partners.bancointer.com.br";

	static final String EMISSOR_SANDBOX = "UAT Partners CDPJ";

	private final InterProperties propriedades;

	@Override
	public void afterPropertiesSet() {
		verificar();
	}

	void verificar() {
		verificarEmissaoDeBoleto();
		if (!propriedades.pixAutomaticoHabilitado()) {
			return;
		}
		String host = hostValidado(propriedades.urlBase());
		if (HOST_SANDBOX.equals(host)) {
			List<Path> certificados = certificadosEm(propriedades.diretorioCredenciais());
			for (Path certificado : certificados) {
				verificarEmissor(certificado);
			}
			log.warn("Pix Automático HABILITADO contra o sandbox do Inter; {} certificado(s) de homologação conferido(s).",
					certificados.size());
			return;
		}
		List<String> liberadas = propriedades.unidadesLiberadasParaPixAutomatico();
		if (liberadas.isEmpty()) {
			throw new AmbienteInterProibidoException("Pix Automático está habilitado contra a PRODUÇÃO do Inter, mas "
					+ "banking.inter.pix-automatico.unidades-liberadas está vazia. Em produção ele só opera para "
					+ "unidades listadas explicitamente.");
		}
		log.warn("Pix Automático HABILITADO contra a PRODUÇÃO do Inter, restrito às unidades {}.", liberadas);
	}

	/**
	 * Recusa a escrita no banco para uma unidade fora do que a configuração permite. No sandbox,
	 * qualquer unidade; em produção, só as de {@code unidades-liberadas}.
	 */
	public void exigirUnidadeLiberada(Unidade unidade) {
		if (!propriedades.pixAutomaticoHabilitado()) {
			throw new PixAutomaticoIndisponivelException("O Pix Automático não está disponível.");
		}
		if (HOST_SANDBOX.equals(hostValidado(propriedades.urlBase()))) {
			return;
		}
		if (!unidadeLiberada(unidade, propriedades.unidadesLiberadasParaPixAutomatico())) {
			throw new PixAutomaticoIndisponivelException(
					"O Pix Automático ainda não está disponível para esta unidade.");
		}
	}

	/**
	 * Emissão de boleto pelo sistema: mesmas regras de ambiente do Pix Automático, com lista própria
	 * ({@code banking.inter.emissao-boleto.unidades-liberadas}) — em produção, vazia impede a subida.
	 */
	private void verificarEmissaoDeBoleto() {
		if (!propriedades.emissaoDeBoletoHabilitada()) {
			return;
		}
		String host = hostValidado(propriedades.urlBase());
		if (HOST_SANDBOX.equals(host)) {
			for (Path certificado : certificadosEm(propriedades.diretorioCredenciais())) {
				verificarEmissor(certificado);
			}
			log.warn("Emissão de boletos HABILITADA contra o sandbox do Inter.");
			return;
		}
		List<String> liberadas = propriedades.unidadesLiberadasParaEmissaoDeBoleto();
		if (liberadas.isEmpty()) {
			throw new AmbienteInterProibidoException("A emissão de boletos está habilitada contra a PRODUÇÃO do "
					+ "Inter, mas banking.inter.emissao-boleto.unidades-liberadas está vazia.");
		}
		log.warn("Emissão de boletos HABILITADA contra a PRODUÇÃO do Inter, restrita às unidades {}.", liberadas);
	}

	/** O sistema pode emitir (ou cancelar) boleto desta unidade? Com a emissão desligada, nunca. */
	public boolean emissaoDeBoletoLiberada(Unidade unidade) {
		if (!propriedades.emissaoDeBoletoHabilitada()) {
			return false;
		}
		if (HOST_SANDBOX.equals(hostValidado(propriedades.urlBase()))) {
			return true;
		}
		return unidadeLiberada(unidade, propriedades.unidadesLiberadasParaEmissaoDeBoleto());
	}

	/** Recusa a emissão/cancelamento de boleto fora do que a configuração permite. */
	public void exigirEmissaoDeBoletoLiberada(Unidade unidade) {
		if (!emissaoDeBoletoLiberada(unidade)) {
			throw new PixAutomaticoIndisponivelException("A emissão de boletos não está liberada para esta unidade.");
		}
	}

	/** Item {@code [idCondominio:][bloco/]numero}; número e bloco comparados sem diferenciar caixa. */
	static boolean unidadeLiberada(Unidade unidade, List<String> liberadas) {
		if (unidade == null || unidade.getNumero() == null) {
			return false;
		}
		Long idCondominio = unidade.getCondominio() != null ? unidade.getCondominio().getId() : null;
		String bloco = unidade.getBloco() == null ? "" : unidade.getBloco().trim();
		String numero = unidade.getNumero().trim();
		for (String item : liberadas) {
			if (item == null || item.isBlank()) {
				continue;
			}
			String resto = item.trim();
			int doisPontos = resto.indexOf(':');
			if (doisPontos >= 0) {
				String condominio = resto.substring(0, doisPontos).trim();
				if (idCondominio == null || !condominio.equals(String.valueOf(idCondominio))) {
					continue;
				}
				resto = resto.substring(doisPontos + 1).trim();
			}
			String blocoDoItem = "";
			int barra = resto.lastIndexOf('/');
			if (barra >= 0) {
				blocoDoItem = resto.substring(0, barra).trim();
				resto = resto.substring(barra + 1).trim();
			}
			if (resto.equalsIgnoreCase(numero) && blocoDoItem.equalsIgnoreCase(bloco)) {
				return true;
			}
		}
		return false;
	}

	/** Só https no host exato do sandbox ou da produção do Inter; devolve o host. */
	static String hostValidado(String urlBase) {
		String host;
		String esquema;
		try {
			URI uri = URI.create(urlBase == null ? "" : urlBase.trim());
			host = uri.getHost();
			esquema = uri.getScheme();
		} catch (IllegalArgumentException e) {
			throw new AmbienteInterProibidoException("banking.inter.url-base inválida: " + urlBase);
		}
		if ("https".equalsIgnoreCase(esquema) && host != null
				&& (HOST_SANDBOX.equalsIgnoreCase(host) || HOST_PRODUCAO.equalsIgnoreCase(host))) {
			return host.toLowerCase();
		}
		throw new AmbienteInterProibidoException("Pix Automático está habilitado, mas banking.inter.url-base ("
				+ urlBase + ") não é https://" + HOST_SANDBOX + " nem https://" + HOST_PRODUCAO + ".");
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
			throw new AmbienteInterProibidoException("Pix Automático está habilitado no sandbox, mas o certificado "
					+ arquivo + " não é de homologação (emissor: " + emissor + "). Só certificados emitidos por \""
					+ EMISSOR_SANDBOX + "\" são aceitos.");
		}
	}

	/** Configuração que apontaria o Pix Automático para um ambiente não permitido. Impede a subida. */
	public static class AmbienteInterProibidoException extends IllegalStateException {

		public AmbienteInterProibidoException(String mensagem) {
			super(mensagem);
		}

		public AmbienteInterProibidoException(String mensagem, Throwable causa) {
			super(mensagem, causa);
		}

	}

}
