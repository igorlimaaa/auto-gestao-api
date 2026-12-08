package br.com.gestaocondial.autogestao.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Recorrência do Pix Automático como o Inter devolve ({@code /pix/v2/rec}). Só o que o sistema usa;
 * o resto (devedor, recebedor, histórico) é ignorado de propósito.
 *
 * @param status CRIADA, APROVADA, REJEITADA, EXPIRADA ou CANCELADA
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InterRecorrencia(String idRec, String status, DadosQr dadosQR) {

	public String pixCopiaECola() {
		return dadosQR == null ? null : dadosQR.pixCopiaECola();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record DadosQr(String jornada, String pixCopiaECola) {
	}

}
