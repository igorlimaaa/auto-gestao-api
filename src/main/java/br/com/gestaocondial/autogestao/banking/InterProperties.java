package br.com.gestaocondial.autogestao.banking;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuração da integração com o Banco Inter. As credenciais NÃO ficam aqui nem no banco de
 * dados: cada condomínio tem a sua própria conta no Inter, e os segredos vivem em arquivos sob
 * {@code diretorioCredenciais}/&lt;idCondominio&gt;/ (ver {@link CredenciaisInterProvider}).
 *
 * <p>{@code escopos} são os escopos de leitura de sempre. O Pix Automático
 * ({@code banking.inter.pix-automatico.*}) só acrescenta os seus — os de escrita — quando
 * {@code habilitado=true}; e, fora do sandbox, só opera para as unidades listadas em
 * {@code unidades-liberadas} (ver {@link GuardaDeAmbienteInter}).</p>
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

	/** Quantos dias antes do vencimento a cobr do mês é criada (entre 2 e 10, exigência do Bacen). */
	public int diasAntesDoVencimentoPixAutomatico() {
		int dias = pixAutomatico == null ? 7 : pixAutomatico.diasAntesDoVencimento();
		return Math.max(2, Math.min(10, dias));
	}

	public List<String> unidadesLiberadasParaPixAutomatico() {
		if (pixAutomatico == null || pixAutomatico.unidadesLiberadas() == null) {
			return List.of();
		}
		// "unidades-liberadas=" vazio pode chegar como [""]: item em branco não libera nada.
		return pixAutomatico.unidadesLiberadas().stream().filter(item -> item != null && !item.isBlank())
				.map(String::trim).toList();
	}

	/**
	 * Pix Automático (Jornada 2). Desligado por padrão em todo profile.
	 *
	 * @param unidadesLiberadas fora do sandbox, as ÚNICAS unidades em que o Pix Automático pode
	 *            escrever no banco. Cada item é {@code [idCondominio:][bloco/]numero} — ex.:
	 *            {@code 1:1203}. Vazia por padrão.
	 * @param diasAntesDoVencimento a partir de quando (D-n) a cobr do mês é criada; padrão 7.
	 */
	public record PixAutomatico(@DefaultValue("false") boolean habilitado, String escopos,
			@DefaultValue List<String> unidadesLiberadas, @DefaultValue("7") int diasAntesDoVencimento) {
	}

}
