package br.com.gestaocondial.autogestao.service;

/**
 * Pix Automático, fase de cobrança: para cada unidade com autorização aprovada, troca o boleto do mês
 * por uma cobrança recorrente (cobr) no Inter, com o mesmo valor e vencimento.
 */
public interface CobrancaPixAutomaticoService {

	/**
	 * Uma rodada: agenda a cobr das competências que entraram na janela (D-n até D-2 do vencimento) e
	 * avança as trocas em andamento (aceite, cancelamento do boleto, pagamento). Devolve quantas
	 * cobranças mudaram de etapa.
	 */
	int processar();

}
