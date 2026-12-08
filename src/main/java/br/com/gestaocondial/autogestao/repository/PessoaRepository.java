package br.com.gestaocondial.autogestao.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import br.com.gestaocondial.autogestao.domain.Pessoa;

public interface PessoaRepository extends JpaRepository<Pessoa, Long>, JpaSpecificationExecutor<Pessoa> {

	List<Pessoa> findByCondominioIdAndEnvioTaxaEmail(Long condominioId, Boolean envioEmail);

	List<Pessoa> findByCondominioId(Long condominioId);

	List<Pessoa> findByUnidadeIdOrderByIdAsc(Long idUnidade);

	long countByCondominioId(Long condominioId);

	/** Cadastro do morador a partir do e-mail do login — base de "a unidade do usuário". */
	List<Pessoa> findByEmailIgnoreCase(String email);

	List<Pessoa> findByEmailIgnoreCaseAndCondominioId(String email, Long condominioId);

	long countByUnidadeId(Long unidadeId);
}
