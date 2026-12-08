package br.com.gestaocondial.autogestao.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import br.com.gestaocondial.autogestao.domain.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.enumeration.SituacaoPixAutomaticoEnum;

public interface AutorizacaoPixAutomaticoRepository extends JpaRepository<AutorizacaoPixAutomatico, Long> {

	/** A mais recente da unidade (a vigente, ou a última encerrada). */
	Optional<AutorizacaoPixAutomatico> findFirstByUnidadeIdOrderByIdDesc(Long idUnidade);

	List<AutorizacaoPixAutomatico> findByUnidadeCondominioIdOrderByIdDesc(Long idCondominio);

	List<AutorizacaoPixAutomatico> findBySituacaoInAndIdRecIsNotNull(Collection<SituacaoPixAutomaticoEnum> situacoes);

}
