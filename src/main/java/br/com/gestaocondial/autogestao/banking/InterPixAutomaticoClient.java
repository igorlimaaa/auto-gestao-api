package br.com.gestaocondial.autogestao.banking;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.RequiredArgsConstructor;

/**
 * Pix Automático (Jornada 2) na API Pix do Inter — padrão Bacen em {@code /pix/v2}. Reaproveita o
 * token e o mTLS do {@link InterCobrancaClient}. É a primeira integração que ESCREVE no banco: só
 * funciona com {@code banking.inter.pix-automatico.habilitado=true}, e quem chama (o service) confere
 * antes a unidade na {@link GuardaDeAmbienteInter}.
 *
 * <p>Comportamento confirmado na conta real (ver {@code docs/pix-automatico-sandbox.md}):
 * {@code vinculo.objeto} aceita no máximo 35 caracteres; o copia-e-cola ({@code dadosQR}) só vem no
 * {@code GET}, não na resposta do {@code POST}.</p>
 */
@Component
@RequiredArgsConstructor
public class InterPixAutomaticoClient {

	/** Limite do Inter para {@code vinculo.objeto} e {@code vinculo.contrato}. */
	public static final int TAMANHO_MAXIMO_DE_TEXTO = 35;

	private final InterCobrancaClient cliente;

	private final InterProperties propriedades;

	private final CredenciaisInterProvider credenciais;

	/** Agência única do Inter, usada quando o credenciais.properties não informa outra. */
	static final String AGENCIA_INTER = "0001";

	/** {@code POST /pix/v2/locrec} — a location do QR da recorrência. */
	public Long criarLocation(Long idCondominio) {
		exigirHabilitado();
		RespostaDeLocation resposta = cliente.executar(idCondominio, c -> c.post()
				.uri("/pix/v2/locrec")
				.retrieve()
				.body(RespostaDeLocation.class));
		if (resposta == null || resposta.id() == null) {
			throw new InterApiException("O Banco Inter não devolveu a location da recorrência.");
		}
		return resposta.id();
	}

	/** {@code POST /pix/v2/rec}; devolve o {@code idRec}. */
	public String criarRecorrencia(Long idCondominio, NovaRecorrencia nova) {
		exigirHabilitado();
		CorpoDaRecorrencia corpo = new CorpoDaRecorrencia(
				new Vinculo(limitar(nova.objeto()), limitar(nova.contrato()), new Devedor(nova.cpfDevedor(), nova.nomeDevedor())),
				new Calendario(nova.dataInicial().toString(), "MENSAL"),
				new Valor(nova.valorMinimoRecebedor() == null ? null : nova.valorMinimoRecebedor().setScale(2).toPlainString()),
				"PERMITE_3R_7D", nova.idLocation());
		InterRecorrencia resposta = cliente.executar(idCondominio, c -> c.post()
				.uri("/pix/v2/rec")
				.contentType(MediaType.APPLICATION_JSON)
				.body(corpo)
				.retrieve()
				.body(InterRecorrencia.class));
		if (resposta == null || resposta.idRec() == null) {
			throw new InterApiException("O Banco Inter não devolveu o identificador da recorrência.");
		}
		return resposta.idRec();
	}

	/** {@code GET /pix/v2/rec/{idRec}} — situação e copia-e-cola. Leitura: não exige a flag. */
	public InterRecorrencia consultarRecorrencia(Long idCondominio, String idRec) {
		InterRecorrencia resposta = cliente.executar(idCondominio, c -> c.get()
				.uri("/pix/v2/rec/{idRec}", idRec)
				.retrieve()
				.body(InterRecorrencia.class));
		if (resposta == null) {
			throw new InterApiException("O Banco Inter não devolveu a recorrência.");
		}
		return resposta;
	}

	/** {@code PATCH /pix/v2/rec/{idRec}} com {@code status=CANCELADA}. */
	public InterRecorrencia cancelarRecorrencia(Long idCondominio, String idRec) {
		exigirHabilitado();
		InterRecorrencia resposta = cliente.executar(idCondominio, c -> c.patch()
				.uri("/pix/v2/rec/{idRec}", idRec)
				.contentType(MediaType.APPLICATION_JSON)
				.body(new Cancelamento("CANCELADA"))
				.retrieve()
				.body(InterRecorrencia.class));
		if (resposta == null) {
			throw new InterApiException("O Banco Inter não confirmou o cancelamento da recorrência.");
		}
		return resposta;
	}

	/**
	 * {@code PUT /pix/v2/cobr/{txid}} — a cobrança do mês dentro da recorrência. O txid é escolhido por
	 * quem cobra e o {@code PUT} é idempotente nele: repetir com o mesmo txid não cria uma segunda.
	 */
	public InterCobrancaRecorrente criarCobranca(Long idCondominio, String txid, NovaCobranca nova) {
		exigirHabilitado();
		CredencialInter credencial = credenciais.buscar(idCondominio).orElseThrow(() -> new InterApiException(
				"Condomínio " + idCondominio + " não tem credenciais do Banco Inter configuradas."));
		if (credencial.contaCorrente() == null) {
			throw new InterApiException("credenciais.properties do condomínio " + idCondominio
					+ " precisa de conta-corrente (recebedor da cobrança do Pix Automático).");
		}
		CorpoDaCobranca corpo = new CorpoDaCobranca(nova.idRec(), nova.infoAdicional(),
				new CalendarioDaCobranca(nova.dataDeVencimento().toString()),
				new ValorDaCobranca(nova.valor().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()), true,
				new Recebedor(credencial.agencia() == null ? AGENCIA_INTER : credencial.agencia(),
						credencial.contaCorrente().replaceAll("\\D", ""), "CORRENTE"));
		InterCobrancaRecorrente resposta = cliente.executar(idCondominio, c -> c.put()
				.uri("/pix/v2/cobr/{txid}", txid)
				.contentType(MediaType.APPLICATION_JSON)
				.body(corpo)
				.retrieve()
				.body(InterCobrancaRecorrente.class));
		if (resposta == null || resposta.status() == null) {
			throw new InterApiException("O Banco Inter não confirmou a cobrança do Pix Automático.");
		}
		return resposta;
	}

	/** {@code GET /pix/v2/cobr/{txid}}; vazio se o banco não a conhece (404). Leitura: não exige a flag. */
	public Optional<InterCobrancaRecorrente> consultarCobranca(Long idCondominio, String txid) {
		try {
			return Optional.ofNullable(cliente.executar(idCondominio, c -> c.get()
					.uri("/pix/v2/cobr/{txid}", txid)
					.retrieve()
					.body(InterCobrancaRecorrente.class)));
		} catch (InterApiException e) {
			if (Integer.valueOf(404).equals(e.getStatusHttp())) {
				return Optional.empty();
			}
			throw e;
		}
	}

	/** {@code PATCH /pix/v2/cobr/{txid}} com {@code status=CANCELADA}. Só antes da data de liquidação. */
	public InterCobrancaRecorrente cancelarCobranca(Long idCondominio, String txid) {
		exigirHabilitado();
		InterCobrancaRecorrente resposta = cliente.executar(idCondominio, c -> c.patch()
				.uri("/pix/v2/cobr/{txid}", txid)
				.contentType(MediaType.APPLICATION_JSON)
				.body(new Cancelamento("CANCELADA"))
				.retrieve()
				.body(InterCobrancaRecorrente.class));
		if (resposta == null) {
			throw new InterApiException("O Banco Inter não confirmou o cancelamento da cobrança do Pix Automático.");
		}
		return resposta;
	}

	/**
	 * {@code POST /pix/v2/cobr/{txid}/retentativa/{data}} (escopo {@code cobr.write}): pede nova tentativa de
	 * débito na data informada, que precisa ser futura. Só vale com a política {@code PERMITE_3R_7D} na
	 * recorrência e sem outra tentativa em aberto.
	 */
	public InterCobrancaRecorrente solicitarRetentativa(Long idCondominio, String txid, LocalDate data) {
		exigirHabilitado();
		InterCobrancaRecorrente resposta = cliente.executar(idCondominio, c -> c.post()
				.uri("/pix/v2/cobr/{txid}/retentativa/{data}", txid, data.toString())
				.retrieve()
				.body(InterCobrancaRecorrente.class));
		if (resposta == null) {
			throw new InterApiException("O Banco Inter não confirmou a retentativa da cobrança do Pix Automático.");
		}
		return resposta;
	}

	private void exigirHabilitado() {
		if (!propriedades.pixAutomaticoHabilitado()) {
			throw new IllegalStateException("Pix Automático desabilitado: nenhuma escrita no banco.");
		}
	}

	static String limitar(String texto) {
		if (texto == null) {
			return null;
		}
		String limpo = texto.trim();
		return limpo.length() <= TAMANHO_MAXIMO_DE_TEXTO ? limpo : limpo.substring(0, TAMANHO_MAXIMO_DE_TEXTO);
	}

	/** O que o sistema decide para a recorrência de uma unidade. */
	public record NovaRecorrencia(Long idLocation, String objeto, String contrato, String cpfDevedor,
			String nomeDevedor, LocalDate dataInicial, BigDecimal valorMinimoRecebedor) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RespostaDeLocation(Long id, String location) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record CorpoDaRecorrencia(Vinculo vinculo, Calendario calendario, Valor valor, String politicaRetentativa,
			Long loc) {
	}

	record Vinculo(String objeto, String contrato, Devedor devedor) {
	}

	record Devedor(String cpf, String nome) {
	}

	record Calendario(String dataInicial, String periodicidade) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record Valor(String valorMinimoRecebedor) {
	}

	record Cancelamento(String status) {
	}

	/** O que o sistema decide para a cobrança do mês. */
	public record NovaCobranca(String idRec, String infoAdicional, LocalDate dataDeVencimento, BigDecimal valor) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	record CorpoDaCobranca(String idRec, String infoAdicional, CalendarioDaCobranca calendario,
			ValorDaCobranca valor, Boolean ajusteDiaUtil, Recebedor recebedor) {
	}

	record CalendarioDaCobranca(String dataDeVencimento) {
	}

	record ValorDaCobranca(String original) {
	}

	record Recebedor(String agencia, String conta, String tipoConta) {
	}

}
