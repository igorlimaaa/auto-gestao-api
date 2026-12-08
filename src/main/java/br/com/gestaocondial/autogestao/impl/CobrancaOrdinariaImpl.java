package br.com.gestaocondial.autogestao.impl;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import br.com.gestaocondial.autogestao.domain.CobrancaOrdinaria;
import br.com.gestaocondial.autogestao.banking.SituacoesDoBanco;
import br.com.gestaocondial.autogestao.config.AlcanceDoPerfil;
import br.com.gestaocondial.autogestao.dto.CobrancaBancoPendenteDto;
import br.com.gestaocondial.autogestao.dto.CobrancaOrdinariaDto;
import br.com.gestaocondial.autogestao.enumeration.OrigemCobrancaEnum;
import br.com.gestaocondial.autogestao.enumeration.SituacaoCobrancaEnum;
import br.com.gestaocondial.autogestao.exception.AcessoNegadoException;
import br.com.gestaocondial.autogestao.exception.CobrancaOrdinariaNaoEncontradaException;
import br.com.gestaocondial.autogestao.mapper.CobrancaOrdinariaMapper;
import br.com.gestaocondial.autogestao.repository.CobrancaBancoPendenteRepository;
import br.com.gestaocondial.autogestao.repository.CobrancaOrdinariaRepository;
import br.com.gestaocondial.autogestao.repository.specification.CobrancaOrdinariaSpecifications;
import br.com.gestaocondial.autogestao.service.CobrancaOrdinariaService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CobrancaOrdinariaImpl implements CobrancaOrdinariaService {

	private final CobrancaOrdinariaRepository cobrancaRepository;

	private final CobrancaOrdinariaMapper mapper;

	private final AlcanceDoPerfil alcanceDoPerfil;

	private final CobrancaBancoPendenteRepository pendenciaRepository;

	@Override
	@Transactional(readOnly = true)
	public List<CobrancaOrdinariaDto> listCobrancas(Long idCondominio, Long idUnidade, LocalDate competencia) {
		Specification<CobrancaOrdinaria> filtro = Specification.allOf(
				CobrancaOrdinariaSpecifications.doCondominio(idCondominio),
				CobrancaOrdinariaSpecifications.doUnidade(idUnidade),
				CobrancaOrdinariaSpecifications.daCompetencia(competencia));

		AlcanceDoPerfil.Alcance alcance = alcanceDoPerfil.alcance();
		return cobrancaRepository.findAll(filtro).stream()
				.filter(c -> alcance.podeVerUnidade(c.getUnidade().getId()))
				.map(c -> comSituacao(c, alcance))
				.toList();
	}

	@Override
	@Transactional(readOnly = true)
	public List<CobrancaBancoPendenteDto> listPendenciasDoBanco(Long idCondominio) {
		if (!alcanceDoPerfil.alcance().amplo()) {
			return List.of();
		}
		return (idCondominio == null
				? pendenciaRepository.findAllByOrderByDataVencimentoAsc()
				: pendenciaRepository.findByIdCondominioOrderByDataVencimentoAsc(idCondominio)).stream()
				.map(p -> new CobrancaBancoPendenteDto(p.getIdCondominio(), p.getCodigoSolicitacao(), p.getSeuNumero(),
						p.getDataVencimento(), p.getValor(), p.getMotivo()))
				.toList();
	}

	@Override
	@Transactional(readOnly = true)
	public CobrancaOrdinariaDto findCobranca(Long idCobrancaOrdinaria) {
		CobrancaOrdinaria cobranca = porId(idCobrancaOrdinaria);
		AlcanceDoPerfil.Alcance alcance = alcanceDoPerfil.alcance();
		if (!alcance.podeVerUnidade(cobranca.getUnidade().getId())) {
			throw new AcessoNegadoException("Você só pode ver as cobranças da sua própria unidade.");
		}
		return comSituacao(cobranca, alcance);
	}

	@Override
	@Transactional
	public CobrancaOrdinariaDto atualizarDadosDePagamento(Long idCobrancaOrdinaria, String pixCopiaCola,
			String linhaDigitavel) {
		CobrancaOrdinaria cobranca = porId(idCobrancaOrdinaria);
		cobranca.setPixCopiaCola(textoOuNulo(pixCopiaCola));
		cobranca.setLinhaDigitavel(textoOuNulo(linhaDigitavel));
		return comSituacao(cobrancaRepository.save(cobranca), alcanceDoPerfil.alcance());
	}

	@Override
	@Transactional
	public CobrancaOrdinariaDto registrarPagamento(Long idCobrancaOrdinaria, LocalDate dataPagamento) {
		CobrancaOrdinaria cobranca = porId(idCobrancaOrdinaria);
		cobranca.setDataPagamento(dataPagamento != null ? dataPagamento : LocalDate.now());
		return comSituacao(cobrancaRepository.save(cobranca), alcanceDoPerfil.alcance());
	}

	private CobrancaOrdinaria porId(Long idCobrancaOrdinaria) {
		return cobrancaRepository.findById(idCobrancaOrdinaria)
				.orElseThrow(() -> new CobrancaOrdinariaNaoEncontradaException(
						"Cobrança " + idCobrancaOrdinaria + " não encontrada."));
	}

	private CobrancaOrdinariaDto comSituacao(CobrancaOrdinaria cobranca, AlcanceDoPerfil.Alcance alcance) {
		CobrancaOrdinariaDto dto = mapper.cobrancaOrdinariaDomainToDto(cobranca);
		SituacaoCobrancaEnum situacao = calcularSituacao(cobranca);
		dto.setSituacao(situacao);
		dto.setPodeVerBoleto(boletoDisponivel(cobranca, situacao) && alcance.podeVer(cobranca.getUnidade().getId()));
		if (cobranca.getOrigemCobranca() == OrigemCobrancaEnum.PIX_AUTOMATICO) {
			// O boleto foi cancelado no banco: linha digitável e Pix dele não valem mais.
			dto.setLinhaDigitavel(null);
			dto.setCodigoBarras(null);
			dto.setPixCopiaCola(null);
		}
		return dto;
	}

	/** Há boleto a abrir: veio do banco e ainda está em aberto (nem paga, nem cancelada). */
	static boolean boletoDisponivel(CobrancaOrdinaria cobranca, SituacaoCobrancaEnum situacao) {
		return cobranca.getCodigoSolicitacao() != null
				&& cobranca.getOrigemCobranca() != OrigemCobrancaEnum.PIX_AUTOMATICO
				&& (situacao == SituacaoCobrancaEnum.PENDENTE || situacao == SituacaoCobrancaEnum.INADIMPLENTE);
	}

	static SituacaoCobrancaEnum calcularSituacao(CobrancaOrdinaria cobranca) {
		if (cobranca.getDataPagamento() != null) {
			return SituacaoCobrancaEnum.PAGO;
		}
		if (SituacoesDoBanco.cancelada(cobranca.getSituacaoBanco())) {
			return SituacaoCobrancaEnum.CANCELADA;
		}
		return LocalDate.now().isAfter(cobranca.getDataVencimento())
				? SituacaoCobrancaEnum.INADIMPLENTE
				: SituacaoCobrancaEnum.PENDENTE;
	}

	private static String textoOuNulo(String valor) {
		return valor == null || valor.isBlank() ? null : valor.trim();
	}

}
