package br.com.gestaocondial.autogestao.banking;

import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Cobrança recorrente do Pix Automático ({@code cobr}) como o Inter devolve — só o que o sistema usa.
 * Situações do padrão Bacen: CRIADA (aguardando o aceite do banco do pagador), ATIVA (aceita, agendada),
 * CONCLUIDA (liquidada), REJEITADA, CANCELADA, EXPIRADA.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InterCobrancaRecorrente(String txid, String idRec, String status) {

	public static final String CRIADA = "CRIADA";

	public static final String ATIVA = "ATIVA";

	public static final String CONCLUIDA = "CONCLUIDA";

	/** Encerrada sem pagamento: não volta mais. */
	public static final Set<String> ENCERRADAS_SEM_PAGAMENTO = Set.of("REJEITADA", "CANCELADA", "EXPIRADA");

	public boolean criada() {
		return CRIADA.equals(status);
	}

	public boolean ativa() {
		return ATIVA.equals(status);
	}

	public boolean concluida() {
		return CONCLUIDA.equals(status);
	}

	public boolean encerradaSemPagamento() {
		return status != null && ENCERRADAS_SEM_PAGAMENTO.contains(status);
	}

	/** Ainda pode ser cancelada por quem cobra. */
	public boolean cancelavel() {
		return criada() || ativa();
	}

}
