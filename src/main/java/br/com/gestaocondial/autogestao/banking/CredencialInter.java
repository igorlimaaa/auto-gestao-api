package br.com.gestaocondial.autogestao.banking;

import java.nio.file.Path;

/**
 * Credenciais OAuth + certificado de cliente (mTLS) de uma conta Inter. {@code agencia} e
 * {@code contaCorrente} (opcionais) são o recebedor da cobrança do Pix Automático.
 */
public record CredencialInter(String clientId, String clientSecret, Path certificado, Path chave, String agencia,
		String contaCorrente) {

	public CredencialInter(String clientId, String clientSecret, Path certificado, Path chave) {
		this(clientId, clientSecret, certificado, chave, null, null);
	}

	/** Nunca imprime o segredo em log. */
	@Override
	public String toString() {
		return "CredencialInter[clientId=" + clientId + "]";
	}

}
