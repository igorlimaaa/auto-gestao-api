package br.com.gestaocondial.autogestao.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import org.springframework.stereotype.Component;

import br.com.gestaocondial.autogestao.domain.Condominio;
import br.com.gestaocondial.autogestao.domain.TaxaExtra;
import br.com.gestaocondial.autogestao.domain.Unidade;
import br.com.gestaocondial.autogestao.repository.TaxaExtraRepository;

import lombok.RequiredArgsConstructor;

/**
 * Quanto a unidade paga na competência — a mesma conta para a cobr do Pix Automático e para o boleto
 * emitido pelo sistema: taxa condominial com o desconto da unidade (isenta: zero) + as parcelas das taxas
 * extras do mês (sem desconto; a isenta paga normalmente).
 */
@Component
@RequiredArgsConstructor
public class ValorDaCobrancaMensal {

	static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");

	private final TaxaExtraRepository taxaExtraRepository;

	/** Valor do mês; nulo se o condomínio não tem taxa cadastrada (e a unidade não é isenta). */
	public Composicao calcular(Unidade unidade, LocalDate competencia) {
		BigDecimal taxa = unidade.isentaDaTaxaOrdinaria() ? BigDecimal.ZERO : valorDaTaxa(unidade);
		if (taxa == null) {
			return null;
		}
		return new Composicao(taxa, taxasExtrasDaCompetencia(unidade.getCondominio(), competencia));
	}

	/** Taxa do condomínio com o desconto da unidade; nula se o condomínio não tem taxa cadastrada. */
	static BigDecimal valorDaTaxa(Unidade unidade) {
		Double taxa = unidade.getCondominio().getValorTaxaCondominial();
		if (taxa == null || taxa <= 0) {
			return null;
		}
		BigDecimal desconto = unidade.getPercentualDescontoTaxa() == null ? BigDecimal.ZERO
				: unidade.getPercentualDescontoTaxa();
		BigDecimal fator = BigDecimal.ONE.subtract(desconto.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
		return BigDecimal.valueOf(taxa).multiply(fator).setScale(2, RoundingMode.HALF_UP);
	}

	/**
	 * Soma das parcelas de taxas extras do condomínio que caem na competência. Cada taxa extra é o valor por
	 * unidade, dividido em {@code numeroParcelas} parcelas (sem parcelas = parcela única) cobradas em meses
	 * seguidos a partir do mês seguinte ao do cadastro; a última parcela absorve o arredondamento. Condomínio
	 * sem {@code possuiTaxaExtra} não soma nada.
	 */
	BigDecimal taxasExtrasDaCompetencia(Condominio condominio, LocalDate competencia) {
		if (!Boolean.TRUE.equals(condominio.getPossuiTaxaExtra())) {
			return BigDecimal.ZERO;
		}
		return taxaExtraRepository.findAllByCondominioId(condominio.getId()).stream()
				.map(taxa -> parcelaNaCompetencia(taxa, competencia)).reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	static BigDecimal parcelaNaCompetencia(TaxaExtra taxa, LocalDate competencia) {
		if (taxa.getValorTaxaExtra() == null || taxa.getValorTaxaExtra() <= 0 || taxa.getDataCadastro() == null) {
			return BigDecimal.ZERO;
		}
		int parcelas = taxa.getNumeroParcelas() == null || taxa.getNumeroParcelas() < 1 ? 1 : taxa.getNumeroParcelas();
		LocalDate primeira = mesDoCadastro(taxa.getDataCadastro()).plusMonths(1);
		long indice = ChronoUnit.MONTHS.between(primeira, competencia.withDayOfMonth(1));
		if (indice < 0 || indice >= parcelas) {
			return BigDecimal.ZERO;
		}
		BigDecimal total = BigDecimal.valueOf(taxa.getValorTaxaExtra()).setScale(2, RoundingMode.HALF_UP);
		BigDecimal parcela = total.divide(BigDecimal.valueOf(parcelas), 2, RoundingMode.HALF_UP);
		return indice == parcelas - 1 ? total.subtract(parcela.multiply(BigDecimal.valueOf(parcelas - 1L))) : parcela;
	}

	private static LocalDate mesDoCadastro(Date data) {
		LocalDate dia = data instanceof java.sql.Date sql ? sql.toLocalDate()
				: data.toInstant().atZone(BRASILIA).toLocalDate();
		return dia.withDayOfMonth(1);
	}

	/** Partes do valor do mês. */
	public record Composicao(BigDecimal taxa, BigDecimal taxasExtras) {

		public BigDecimal total() {
			return taxa.add(taxasExtras);
		}

		public boolean temTaxasExtras() {
			return taxasExtras.signum() > 0;
		}

		/** "Taxa condominial 01/2027", "... + taxa extra" ou "Taxa extra 01/2027" (isenta). */
		public String descricao(String mesAno) {
			if (!temTaxasExtras()) {
				return "Taxa condominial " + mesAno;
			}
			return taxa.signum() == 0 ? "Taxa extra " + mesAno : "Taxa condominial " + mesAno + " + taxa extra";
		}
	}

}
