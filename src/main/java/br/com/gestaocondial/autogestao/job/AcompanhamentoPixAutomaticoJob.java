package br.com.gestaocondial.autogestao.job;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import br.com.gestaocondial.autogestao.banking.InterProperties;
import br.com.gestaocondial.autogestao.service.PixAutomaticoService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * A cada 30 minutos, reconsulta no Inter as autorizações de Pix Automático ainda ativas (aguardando o
 * morador ou aprovadas) e atualiza a situação — aprovação, recusa, expiração ou cancelamento pelo
 * pagador. Só leitura no banco. Webhook fica para depois. Com o Pix Automático desligado, não roda.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AcompanhamentoPixAutomaticoJob {

	private final PixAutomaticoService pixAutomatico;

	private final InterProperties propriedades;

	@Scheduled(cron = "0 */30 * * * *")
	public void acompanhar() {
		if (!propriedades.pixAutomaticoHabilitado()) {
			return;
		}
		try {
			int mudancas = pixAutomatico.acompanhar();
			if (mudancas > 0) {
				log.info("Acompanhamento do Pix Automático: {} autorização(ões) mudaram de situação.", mudancas);
			}
		} catch (RuntimeException e) {
			log.error("Acompanhamento do Pix Automático falhou.", e);
		}
	}

}
