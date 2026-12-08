package br.com.gestaocondial.autogestao.enumeration;

import java.util.Set;

/**
 * Passo da cobrança do mês feita pelo Pix Automático (cobr). Sem pagamento até o vencimento (16h), ou
 * com FALHOU/NAO_PAGA antes disso, o sistema emite o boleto do mês (se a emissão estiver ligada) e a etapa
 * vira SUBSTITUIDA_POR_BOLETO.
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

	/** A cobr terminou sem pagamento (recusada, cancelada ou expirada). */
	NAO_PAGA,

	/**
	 * O Pix não foi pago até o vencimento: a cobr foi cancelada (quando o banco ainda deixou) e o mês passou a
	 * ser cobrado por boleto. O job ainda confere a cobr por alguns dias — se ela liquidar mesmo assim, o
	 * boleto é cancelado.
	 */
	SUBSTITUIDA_POR_BOLETO;

	/** Etapas em que o job ainda tem algo a fazer. */
	public static final Set<EtapaPixAutomaticoEnum> EM_ANDAMENTO = Set.of(AGENDANDO, AGUARDANDO_ACEITE, ATIVA);

}
