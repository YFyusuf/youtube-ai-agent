package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.PipelineMode;
import jakarta.validation.constraints.NotNull;

public record UpdateModeRequest(@NotNull(message = "mode boş olamaz") PipelineMode mode) {
}
