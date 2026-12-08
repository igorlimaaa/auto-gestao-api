package br.com.gestaocondial.autogestao.banking;

import java.math.BigDecimal;
import java.time.LocalDate;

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

}
