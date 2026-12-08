package br.com.gestaocondial.autogestao.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static jakarta.persistence.GenerationType.IDENTITY;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import br.com.gestaocondial.autogestao.enumeration.EtapaBoletoEnum;
import br.com.gestaocondial.autogestao.enumeration.EtapaPixAutomaticoEnum;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Cobrança mensal da taxa ordinária de uma {@link Unidade} — nunca de uma {@link Pessoa}, para
 * que a troca de morador não afete o histórico de pagamento. Nasce da importação
 * do Banco Inter ({@code SincronizacaoBancariaImpl}) — o banco é a única origem das cobranças; não há
 * criação nem exclusão manual.
 */
@Entity
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Table(name = "tb_cobranca_ordinaria")
public class CobrancaOrdinaria {

	@Id
	@GeneratedValue(strategy = IDENTITY)
	@Column(name = "id_cobranca_ordinaria")
	private Long id;

	@ManyToOne(optional = false)
	@JoinColumn(name = "id_unidade", nullable = false)
	private Unidade unidade;

	/** Sempre o dia 1 do mês a que a cobrança se refere. */
	@Column(name = "dt_competencia", nullable = false)
	private LocalDate competencia;

	@Column(name = "dt_vencimento", nullable = false)
	private LocalDate dataVencimento;

	/** Snapshot de {@code condominio.valorTaxaCondominial}, já com o desconto da unidade, no momento da geração. */
	@Column(name = "vl_cobranca")
	private Double valor;

	@Column(name = "ds_pix_copia_cola", columnDefinition = "text")
	private String pixCopiaCola;

	@Column(name = "ds_linha_digitavel", length = 100)
	private String linhaDigitavel;

	@Column(name = "dt_pagamento")
	private LocalDate dataPagamento;

	/** Id da cobrança no Banco Inter — chave de toda consulta ao banco. Imutável. */
	@Column(name = "ds_codigo_solicitacao", length = 40, unique = true)
	private String codigoSolicitacao;

	/** "&lt;unidade&gt;-&lt;ano&gt;", ex.: "1203-26". Imutável. */
	@Column(name = "ds_seu_numero", length = 30)
	private String seuNumero;

	@Column(name = "ds_nosso_numero", length = 30)
	private String nossoNumero;

	@Column(name = "ds_codigo_barras", length = 60)
	private String codigoBarras;

	@Column(name = "ds_txid", length = 40)
	private String txid;

	@Column(name = "dt_emissao")
	private LocalDate dataEmissao;

	/** Situação como o banco informa (A_RECEBER, ATRASADO, RECEBIDO...). Mutável. */
	@Column(name = "ds_situacao_banco", length = 30)
	private String situacaoBanco;

	@Column(name = "vl_total_recebido")
	private Double valorTotalRecebido;

	/** PIX ou BOLETO. */
	@Column(name = "ds_origem_recebimento", length = 10)
	private String origemRecebimento;

	@Column(name = "dt_ultima_sincronizacao")
	private LocalDateTime dataUltimaSincronizacao;

	@Column(name = "dt_cadastro", nullable = false)
	private LocalDateTime dataCadastro;

	/** BOLETO até a troca pelo Pix Automático estar concluída (boleto cancelado no banco). */
	@Enumerated(EnumType.STRING)
	@Column(name = "ds_origem_cobranca", nullable = false, length = 20)
	private OrigemCobrancaEnum origemCobranca = OrigemCobrancaEnum.BOLETO;

	/** Passo da troca do boleto pela cobr do Pix Automático; nulo se a unidade não entrou nela. */
	@Enumerated(EnumType.STRING)
	@Column(name = "ds_etapa_pix_automatico", length = 30)
	private EtapaPixAutomaticoEnum etapaPixAutomatico;

	/** txid da cobr ({@code PUT /pix/v2/cobr/{txid}}) — determinístico por unidade, competência e tentativa. */
	@Column(name = "ds_txid_pix_automatico", length = 35, unique = true)
	private String txidPixAutomatico;

	/** Situação da cobr como o banco informa (CRIADA, ATIVA, CONCLUIDA, REJEITADA, CANCELADA, EXPIRADA). */
	@Column(name = "ds_situacao_cobr", length = 20)
	private String situacaoCobr;

	@Column(name = "nr_tentativas_pix_automatico", nullable = false)
	private int tentativasPixAutomatico;

	/** Emissão do boleto pelo sistema; nula para boleto importado do banco ou cobrança só por Pix. */
	@Enumerated(EnumType.STRING)
	@Column(name = "ds_etapa_boleto", length = 20)
	private EtapaBoletoEnum etapaBoleto;

	/** Motivo da última falha na emissão do boleto. Nunca carrega corpo de resposta do banco. */
	@Column(name = "ds_falha_boleto", length = 200)
	private String falhaBoleto;

	/** Quanto do valor (cobr do Pix ou boleto emitido pelo sistema) veio das taxas extras da competência. */
	@Column(name = "vl_taxas_extras")
	private Double valorTaxasExtras;

	/** Motivo da última falha ou do desfazimento. Nunca carrega corpo de resposta do banco. */
	@Column(name = "ds_falha_pix_automatico", length = 200)
	private String falhaPixAutomatico;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "id_autorizacao_pix_automatico")
	private AutorizacaoPixAutomatico autorizacaoPixAutomatico;

	/** Trava otimista: o job dos boletos e o do Pix Automático gravam a mesma linha. */
	@Version
	@Column(name = "nr_versao", nullable = false)
	private Long versao;

	@PrePersist
	protected void aoPersistir() {
		if (this.dataCadastro == null) {
			this.dataCadastro = LocalDateTime.now();
		}
	}

}
