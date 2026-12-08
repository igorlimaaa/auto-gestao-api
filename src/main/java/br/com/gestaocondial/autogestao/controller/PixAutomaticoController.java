package br.com.gestaocondial.autogestao.controller;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

import br.com.gestaocondial.autogestao.api.PixAutomaticoApi;
import br.com.gestaocondial.autogestao.api.model.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.mapper.PixAutomaticoApiMapper;
import br.com.gestaocondial.autogestao.service.PixAutomaticoService;

import lombok.RequiredArgsConstructor;

/** Regras de quem pode o quê vivem no service ({@code PixAutomaticoImpl}); aqui só a permissão base. */
@RestController
@RequiredArgsConstructor
public class PixAutomaticoController implements PixAutomaticoApi {

	private final PixAutomaticoService pixAutomaticoService;

	private final PixAutomaticoApiMapper apiMapper;

	@Override
	@PreAuthorize("hasAuthority('COBRANCA_LER')")
	public ResponseEntity<AutorizacaoPixAutomatico> ativarPixAutomatico(Long idUnidade) {
		return semCache(apiMapper.toApi(pixAutomaticoService.ativar(idUnidade)));
	}

	@Override
	@PreAuthorize("hasAuthority('COBRANCA_LER')")
	public ResponseEntity<AutorizacaoPixAutomatico> consultarPixAutomatico(Long idUnidade) {
		return semCache(apiMapper.toApi(pixAutomaticoService.consultar(idUnidade)));
	}

	@Override
	@PreAuthorize("hasAuthority('COBRANCA_LER')")
	public ResponseEntity<AutorizacaoPixAutomatico> cancelarPixAutomatico(Long idUnidade) {
		return semCache(apiMapper.toApi(pixAutomaticoService.cancelar(idUnidade)));
	}

	@Override
	@PreAuthorize("hasAuthority('COBRANCA_LER')")
	public ResponseEntity<List<AutorizacaoPixAutomatico>> listarPixAutomatico(Long idCondominio) {
		return semCache(apiMapper.toApiList(pixAutomaticoService.listar(idCondominio)));
	}

	/** Dado financeiro (CPF do devedor vai no QR): nada de cache no navegador nem em intermediários. */
	private static <T> ResponseEntity<T> semCache(T corpo) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(corpo);
	}

}
