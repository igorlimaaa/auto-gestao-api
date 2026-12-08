package br.com.gestaocondial.autogestao.exception;

/** A unidade nunca pediu o Pix Automático. 404. */
public class AutorizacaoPixAutomaticoNaoEncontradaException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public AutorizacaoPixAutomaticoNaoEncontradaException(String message) {
		super(message);
	}

}
