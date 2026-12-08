package br.com.gestaocondial.autogestao.domain;

import static jakarta.persistence.GenerationType.IDENTITY;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Autorização de Pix Automático (Jornada 2) de uma unidade: a recorrência criada no Inter e o
 * copia-e-cola que o morador usa para autorizar no app do banco dele. O devedor é o morador que pediu
 * — o banco só aceita a autorização do titular do CPF informado.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "tb_autorizacao_pix_automatico")
public class AutorizacaoPixAutomatico {

	@Id
	@GeneratedValue(strategy = IDENTITY)
	@Column(name = "id_autorizacao_pix_automatico")
	private Long id;

	@ManyToOne(fetch = FetchType.EAGER, optional = false)
	@JoinColumn(name = "id_unidade", nullable = false)
	private Unidade unidade;

	@ManyToOne(fetch = FetchType.EAGER, optional = false)
	@JoinColumn(name = "id_pessoa_devedor", nullable = false)
	private Pessoa devedor;

	@Column(name = "ds_id_rec", length = 40, unique = true)
	private String idRec;

	@Column(name = "nr_id_location")
	private Long idLocation;

	@Column(name = "ds_contrato", nullable = false, length = 35)
	private String contrato;

	@Column(name = "ds_pix_copia_cola", columnDefinition = "text")
	private String pixCopiaECola;

	@Enumerated(EnumType.STRING)
	@Column(name = "ds_situacao", nullable = false, length = 20)
	private SituacaoPixAutomaticoEnum situacao;

	@Column(name = "vl_minimo_recebedor", precision = 12, scale = 2)
	private BigDecimal valorMinimoRecebedor;

	@Column(name = "dt_inicial", nullable = false)
	private LocalDate dataInicial;

	@Column(name = "dt_cadastro", nullable = false)
	private LocalDateTime dataCadastro;

	@Column(name = "dt_atualizacao", nullable = false)
	private LocalDateTime dataAtualizacao;

	@Column(name = "dt_ultima_consulta_banco")
	private LocalDateTime dataUltimaConsultaBanco;

	@PrePersist
	protected void aoPersistir() {
		LocalDateTime agora = LocalDateTime.now();
		if (dataCadastro == null) {
			dataCadastro = agora;
		}
		dataAtualizacao = agora;
	}

	@PreUpdate
	protected void aoAtualizar() {
		dataAtualizacao = LocalDateTime.now();
	}

}
