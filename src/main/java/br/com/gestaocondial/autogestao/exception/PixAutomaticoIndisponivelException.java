package br.com.gestaocondial.autogestao.exception;

/**
 * O Pix Automático não pode ser usado nesta unidade agora: desligado, unidade fora da lista liberada,
 * já existe autorização ativa, ou falta o que a recorrência exige (cobrança de referência). 409.
 */
public class PixAutomaticoIndisponivelException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public PixAutomaticoIndisponivelException(String message) {
		super(message);
	}

}
