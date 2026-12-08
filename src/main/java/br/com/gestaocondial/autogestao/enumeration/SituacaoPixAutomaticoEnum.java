package br.com.gestaocondial.autogestao.enumeration;

/**
 * Situação da autorização de Pix Automático, nos mesmos termos do Bacen/Inter, mais
 * {@link #PENDENTE} — o intervalo entre criar a location e o banco confirmar a recorrência.
 */
public enum SituacaoPixAutomaticoEnum {

	/** Location criada; a recorrência ainda não foi confirmada pelo banco. */
	PENDENTE,
	/** Recorrência criada no banco, aguardando o morador autorizar no app dele. */
	CRIADA,
	/** Autorizada pelo pagador. */
	APROVADA,
	/** Recusada pelo pagador. */
	REJEITADA,
	/** Não autorizada no prazo. */
	EXPIRADA,
	/** Cancelada pelo recebedor (síndico/morador pelo sistema) ou pelo pagador. */
	CANCELADA;

	/** Bloqueia uma nova ativação para a mesma unidade. */
	public boolean ativa() {
		return this == PENDENTE || this == CRIADA || this == APROVADA;
	}

	/** Situação do banco → situação local; desconhecida vira {@code null} (não altera nada). */
	public static SituacaoPixAutomaticoEnum doBanco(String status) {
		if (status == null) {
			return null;
		}
		return switch (status.trim().toUpperCase()) {
		case "CRIADA" -> CRIADA;
		case "APROVADA" -> APROVADA;
		case "REJEITADA" -> REJEITADA;
		case "EXPIRADA" -> EXPIRADA;
		case "CANCELADA" -> CANCELADA;
		default -> null;
		};
	}

}
