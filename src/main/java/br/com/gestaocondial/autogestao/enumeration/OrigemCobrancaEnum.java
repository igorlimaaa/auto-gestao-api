package br.com.gestaocondial.autogestao.enumeration;

/** Como a cobrança do mês é cobrada no banco. */
public enum OrigemCobrancaEnum {

	/** Boleto (com Pix) emitido pelo Inter — o padrão. */
	BOLETO,

	/** Cobrança recorrente (cobr) do Pix Automático; o boleto daquele mês foi cancelado no banco. */
	PIX_AUTOMATICO

}
