package br.com.gestaocondial.autogestao.service;

/**
 * Pix Automático, fase de cobrança: para cada unidade com autorização aprovada, a cobrança do mês nasce
 * como cobrança recorrente (cobr) no Inter.
 */
public interface CobrancaPixAutomaticoService {

	/**
	 * Uma rodada: avança as cobr em andamento (aceite, pagamento, recusa), confere as que foram substituídas
	 * por boleto e agenda as competências que entraram na janela (D-n até D-2 do vencimento). Devolve
	 * quantas cobranças mudaram.
	 */
	int processar();

}
