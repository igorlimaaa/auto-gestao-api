package br.com.gestaocondial.autogestao.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;

/**
 * Situação do Pix Automático de uma unidade.
 *
 * @param pixCopiaECola só enquanto a autorização aguarda o morador ({@code CRIADA})
 * @param podeCancelar quem pede pode cancelar (morador da unidade, síndico, administrador) e ela está ativa
 * @param taxaAcimaDoMinimo aprovada, e a taxa do condomínio subiu acima do mínimo da autorização
 */
public record AutorizacaoPixAutomaticoDto(Long id, Long idUnidade, String rotuloDaUnidade,
		SituacaoPixAutomaticoEnum situacao, String pixCopiaECola, BigDecimal valorMinimoRecebedor,
		LocalDate dataInicial, LocalDateTime dataCadastro, LocalDateTime dataAtualizacao, boolean podeCancelar,
		BigDecimal valorTaxaCondominialAtual, boolean taxaAcimaDoMinimo) {

}
