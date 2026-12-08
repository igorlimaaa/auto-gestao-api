package br.com.gestaocondial.autogestao.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.service.EmissaoDeBoletoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * De hora em hora, no minuto 40 (o Pix Automático roda no 20, a sincronização dos boletos no 0): emite os
 * boletos do mês. Com {@code banking.inter.emissao-boleto.habilitado=false} (padrão em todo profile), não
 * roda. {@code banking.inter.emissao-boleto.cron=-} desliga só este job.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmissaoDeBoletosJob {

	private final EmissaoDeBoletoService emissao;

	private final InterProperties propriedades;

	@Scheduled(cron = "${banking.inter.emissao-boleto.cron:0 40 * * * *}", zone = "America/Sao_Paulo")
	public void processar() {
		if (!propriedades.emissaoDeBoletoHabilitada()) {
			return;
		}
		try {
			int mudancas = emissao.processar();
			if (mudancas > 0) {
				log.info("Emissão de boletos: {} cobrança(s) mudaram.", mudancas);
			}
		} catch (RuntimeException e) {
			log.error("Emissão de boletos falhou.", e);
		}
	}

}
