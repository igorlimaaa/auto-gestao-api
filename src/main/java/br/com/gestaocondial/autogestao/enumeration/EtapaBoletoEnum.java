package br.com.gestaocondial.autogestao.enumeration;

/**
 * Emissão do boleto do mês pelo próprio sistema ({@code POST /cobranca/v3/cobrancas}). O estado é gravado
 * antes de chamar o banco: o {@code POST} não é idempotente, e uma falha no meio é retomada procurando o
 * boleto na listagem antes de emitir de novo.
 */
public enum EtapaBoletoEnum {

	/** Gravado para emitir; o banco ainda não confirmou o código do boleto. */
	EMITINDO,

	/** Emitido: a cobrança tem {@code codigoSolicitacao} e segue com a sincronização dos boletos. */
	EMITIDO,

	/** O banco recusou a emissão. A unidade ficou sem boleto no mês — a gestão precisa agir. */
	FALHOU

}
