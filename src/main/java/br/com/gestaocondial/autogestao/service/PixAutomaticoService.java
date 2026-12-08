package br.com.gestaocondial.autogestao.service;

import java.util.List;

import br.com.gestaocondial.autogestao.dto.AutorizacaoPixAutomaticoDto;

/** Pix Automático (Jornada 2): adesão do morador, consulta, cancelamento e acompanhamento. */
public interface PixAutomaticoService {

	/**
	 * O morador da unidade pede o Pix Automático: cria a location e a recorrência no Inter e devolve
	 * o copia-e-cola para ele autorizar no app do banco. Se já houver uma ativa, devolve a mesma (sem
	 * nova chamada ao banco).
	 */
	AutorizacaoPixAutomaticoDto ativar(Long idUnidade);

	/** A autorização mais recente da unidade (vigente ou a última encerrada). */
	AutorizacaoPixAutomaticoDto consultar(Long idUnidade);

	/** Cancela no banco a autorização ativa da unidade. */
	AutorizacaoPixAutomaticoDto cancelar(Long idUnidade);

	/** Situação mais recente de cada unidade do condomínio que já pediu o Pix Automático. */
	List<AutorizacaoPixAutomaticoDto> listar(Long idCondominio);

	/** Reconsulta no banco as autorizações ativas e atualiza a situação. Devolve quantas mudaram. */
	int acompanhar();

}
