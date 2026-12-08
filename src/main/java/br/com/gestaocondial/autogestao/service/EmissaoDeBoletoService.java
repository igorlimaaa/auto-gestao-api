package br.com.gestaocondial.autogestao.service;

/**
 * Emissão dos boletos do mês pelo próprio sistema (o internet banking deixou de emitir).
 */
public interface EmissaoDeBoletoService {

	/**
	 * Uma rodada: emite o boleto de quem tem Pix Automático e não pagou até o vencimento (16h), retoma as
	 * emissões interrompidas e emite, 15 dias antes do vencimento, o boleto de quem não tem Pix Automático.
	 * Devolve quantas cobranças mudaram.
	 */
	int processar();

}
