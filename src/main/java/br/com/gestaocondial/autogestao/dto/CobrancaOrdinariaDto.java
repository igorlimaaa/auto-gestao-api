package br.com.gestaocondial.autogestao.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;

import br.com.gestaocondial.autogestao.enumeration.EtapaBoletoEnum;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoCobrancaEnum;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
public class CobrancaOrdinariaDto {

	private Long id;
	private UnidadeDto unidade;
	private LocalDate competencia;
	private LocalDate dataVencimento;
	private Double valor;
	private String pixCopiaCola;
	private String linhaDigitavel;
	private LocalDate dataPagamento;
	private String codigoBarras;
	private Double valorTotalRecebido;
	private String origemRecebimento;
	private LocalDateTime dataUltimaSincronizacao;
	/** Preenchido quando a cobrança veio do banco; nulo para cobranças só locais. */
	private String codigoSolicitacao;

	/** Calculado pelo service: há boleto a abrir e o perfil da requisição pode vê-lo. */
	private Boolean podeVerBoleto;

	/** BOLETO, ou PIX_AUTOMATICO depois que o boleto do mês foi trocado pela cobr. */
	private OrigemCobrancaEnum origemCobranca;

	/** Passo da troca pelo Pix Automático; nulo quando a unidade não entrou nela. */
	private EtapaPixAutomaticoEnum etapaPixAutomatico;

	private EtapaBoletoEnum etapaBoleto;

	/** Calculada pelo service a partir de {@code dataPagamento}/{@code dataVencimento}. */
	private SituacaoCobrancaEnum situacao;

}
