package br.com.gestaocondial.autogestao.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.service.CobrancaPixAutomaticoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * De hora em hora (minuto 20, longe da sincronização dos boletos): troca o boleto do mês pela cobr do
 * Pix Automático nas unidades com autorização aprovada e acompanha as trocas em andamento. Com o Pix
 * Automático desligado, não roda. {@code banking.inter.pix-automatico.cron-cobranca=-} desliga só este job
 * (o profile {@code pix-producao-local} já vem assim: teste de adesão sem nenhuma cobr real).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CobrancaPixAutomaticoJob {

	private final CobrancaPixAutomaticoService cobrancaPixAutomatico;

	private final InterProperties propriedades;

	@Scheduled(cron = "${banking.inter.pix-automatico.cron-cobranca:0 20 * * * *}")
	public void processar() {
		if (!propriedades.pixAutomaticoHabilitado()) {
			return;
		}
		try {
			int mudancas = cobrancaPixAutomatico.processar();
			if (mudancas > 0) {
				log.info("Cobrança do Pix Automático: {} cobrança(s) mudaram de etapa.", mudancas);
			}
		} catch (RuntimeException e) {
			log.error("Cobrança do Pix Automático falhou.", e);
		}
	}

}
