package br.com.gestaocondial.autogestao.enumeration;

import java.util.Set;

/**
 * Passo em que está a troca do boleto do mês pela cobrança do Pix Automático. A regra que tudo isto
 * protege: a unidade nunca fica sem cobrança nem com duas. O boleto só é cancelado depois que a cobr
 * foi aceita ({@code ATIVA}); se ela não for aceita a tempo, é a cobr que se cancela e o boleto fica.
 */
public enum EtapaPixAutomaticoEnum {

	/** txid reservado e gravado; o {@code PUT /cobr} ainda não foi confirmado. */
	AGENDANDO,

	/** cobr criada no banco, aguardando o aceite do banco do pagador. Boleto ainda vale. */
	AGUARDANDO_ACEITE,

	/** cobr aceita; falta cancelar o boleto no banco. Boleto ainda vale. */
	CANCELANDO_BOLETO,

	/** Boleto cancelado: a cobrança do mês agora é só a cobr. */
	ATIVA,

	/** cobr liquidada. */
	PAGA,

	/** A cobr foi cancelada por este sistema (não aceita a tempo, boleto pago antes...). Boleto vale. */
	DESFEITA,

	/** O banco recusou a cobr antes da troca (recusa, cancelamento, expiração). Boleto vale. */
	FALHOU,

	/**
	 * A cobr não foi paga depois da troca (recusada nas retentativas, cancelada pelo pagador). O boleto
	 * já tinha sido cancelado: a unidade fica em aberto, e o síndico precisa emitir outro boleto.
	 */
	NAO_PAGA;

	/** Etapas em que o job ainda tem algo a fazer. */
	public static final Set<EtapaPixAutomaticoEnum> EM_ANDAMENTO = Set.of(AGENDANDO, AGUARDANDO_ACEITE,
			CANCELANDO_BOLETO, ATIVA);

}
