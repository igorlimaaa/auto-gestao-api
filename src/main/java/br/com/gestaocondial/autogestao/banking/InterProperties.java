package br.com.gestaocondial.autogestao.banking;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuração da integração com o Banco Inter. As credenciais NÃO ficam aqui nem no banco de
 * dados: cada condomínio tem a sua própria conta no Inter, e os segredos vivem em arquivos sob
 * {@code diretorioCredenciais}/&lt;idCondominio&gt;/ (ver {@link CredenciaisInterProvider}).
 *
 * <p>{@code escopos} são os escopos de leitura de sempre. O Pix Automático
 * ({@code banking.inter.pix-automatico.*}) só acrescenta os seus — os de escrita — quando
 * {@code habilitado=true}, e hoje isso só acontece no profile {@code hml} (sandbox), vigiado pela
 * {@link GuardaDeAmbienteInter}.</p>
 */
@ConfigurationProperties(prefix = "banking.inter")
public record InterProperties(String urlBase, String diretorioCredenciais, String escopos,
		@DefaultValue PixAutomatico pixAutomatico) {

	/** Escopos pedidos no token: os de sempre, mais os do Pix Automático se ele estiver ligado. */
	public String escoposDoToken() {
		if (pixAutomatico == null || !pixAutomatico.habilitado() || pixAutomatico.escopos() == null
				|| pixAutomatico.escopos().isBlank()) {
			return escopos;
		}
		return escopos + " " + pixAutomatico.escopos().trim();
	}

	public boolean pixAutomaticoHabilitado() {
		return pixAutomatico != null && pixAutomatico.habilitado();
	}

	/** Pix Automático (Jornada 2). Desligado por padrão em todo profile, exceto {@code hml}. */
	public record PixAutomatico(@DefaultValue("false") boolean habilitado, String escopos) {
	}

}
