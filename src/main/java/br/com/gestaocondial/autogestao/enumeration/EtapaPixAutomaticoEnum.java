package br.com.gestaocondial.autogestao.enumeration;

import java.util.Set;

/**
 * Passo da cobrança do mês feita pelo Pix Automático (cobr). Não há boleto de reserva: os boletos
 * recorrentes do condomínio deixaram de ser emitidos, então FALHOU e NAO_PAGA deixam a unidade em
 * aberto e pedem que a gestão combine outra forma de pagamento.
 */
public enum EtapaPixAutomaticoEnum {

	/** Cobrança e txid gravados; o {@code PUT /cobr} ainda não foi confirmado. */
	AGENDANDO,

	/** cobr criada no banco, aguardando o aceite do banco do pagador. */
	AGUARDANDO_ACEITE,

	/** cobr aceita e agendada para o vencimento. */
	ATIVA,

	/** cobr liquidada. */
	PAGA,

	/** O banco recusou criar a cobr, ou o prazo para agendá-la passou. A unidade ficou sem cobrança. */
	FALHOU,

	/** A cobr terminou sem pagamento (recusada, cancelada ou expirada, inclusive após as retentativas). */
	NAO_PAGA;

	/** Etapas em que o job ainda tem algo a fazer. */
	public static final Set<EtapaPixAutomaticoEnum> EM_ANDAMENTO = Set.of(AGENDANDO, AGUARDANDO_ACEITE, ATIVA);

}
