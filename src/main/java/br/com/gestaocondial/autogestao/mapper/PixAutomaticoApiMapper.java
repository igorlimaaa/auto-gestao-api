package br.com.gestaocondial.autogestao.mapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import org.mapstruct.Mapper;

import br.com.gestaocondial.autogestao.api.model.AutorizacaoPixAutomatico;
import br.com.gestaocondial.autogestao.dto.AutorizacaoPixAutomaticoDto;

@Mapper(componentModel = "spring")
public interface PixAutomaticoApiMapper {

	AutorizacaoPixAutomatico toApi(AutorizacaoPixAutomaticoDto dto);

	List<AutorizacaoPixAutomatico> toApiList(List<AutorizacaoPixAutomaticoDto> dtos);

	default OffsetDateTime map(LocalDateTime value) {
		return value == null ? null : value.atZone(ZoneId.systemDefault()).toOffsetDateTime();
	}

	default Double map(BigDecimal value) {
		return value == null ? null : value.doubleValue();
	}

}
