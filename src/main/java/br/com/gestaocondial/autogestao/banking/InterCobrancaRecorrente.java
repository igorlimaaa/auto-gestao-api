package br.com.gestaocondial.autogestao.banking;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Cobrança recorrente do Pix Automático ({@code cobr}) como o Inter devolve — só o que o sistema usa.
 * Situações do padrão Bacen: CRIADA (aguardando o aceite do banco do pagador), ATIVA (aceita, agendada),
 * CONCLUIDA (liquidada), REJEITADA, CANCELADA, EXPIRADA. {@code tentativas} é o histórico de débitos
 * ({@code CobRTentativas}): cada um com a data de liquidação, a situação e, se recusado, o código.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InterCobrancaRecorrente(String txid, String idRec, String status, List<Tentativa> tentativas) {

	public static final String CRIADA = "CRIADA";

	public static final String ATIVA = "ATIVA";

	public static final String CONCLUIDA = "CONCLUIDA";

	/** Encerrada sem pagamento: não volta mais. */
	public static final Set<String> ENCERRADAS_SEM_PAGAMENTO = Set.of("REJEITADA", "CANCELADA", "EXPIRADA");

	public InterCobrancaRecorrente(String txid, String idRec, String status) {
		this(txid, idRec, status, List.of());
	}

	public InterCobrancaRecorrente {
		tentativas = tentativas == null ? List.of() : List.copyOf(tentativas);
	}

	public boolean criada() {
		return CRIADA.equals(status);
	}

	public boolean ativa() {
		return ATIVA.equals(status);
	}

	public boolean concluida() {
		return CONCLUIDA.equals(status);
	}

	public boolean encerradaSemPagamento() {
		return status != null && ENCERRADAS_SEM_PAGAMENTO.contains(status);
	}

	/** Ainda pode ser cancelada por quem cobra. */
	public boolean cancelavel() {
		return criada() || ativa();
	}

	/** Há débito pedido e ainda não liquidado nem recusado: o banco não aceita outra retentativa. */
	public boolean temTentativaEmAberto() {
		return tentativas.stream().anyMatch(Tentativa::emAberto);
	}

	/** A tentativa de liquidação mais recente (a de maior data; empate, a última da lista). */
	public Optional<Tentativa> ultimaTentativa() {
		return tentativas.stream().max(Comparator.comparing(Tentativa::data,
				Comparator.nullsFirst(Comparator.naturalOrder())));
	}

	/** Uma tentativa de débito da cobr. */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Tentativa(String dataLiquidacao, String tipo, String status, String endToEndId,
			Rejeicao rejeicao) {

		public boolean emAberto() {
			return "SOLICITADA".equals(status) || "AGENDADA".equals(status);
		}

		public boolean rejeitada() {
			return "REJEITADA".equals(status);
		}

		public String codigoDeRejeicao() {
			return rejeicao == null ? null : rejeicao.codigo();
		}

		public LocalDate data() {
			if (dataLiquidacao == null) {
				return null;
			}
			try {
				return LocalDate.parse(dataLiquidacao.length() > 10 ? dataLiquidacao.substring(0, 10) : dataLiquidacao);
			} catch (DateTimeParseException e) {
				return null;
			}
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Rejeicao(String codigo, String descricao) {
	}

}
