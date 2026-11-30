package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;

import java.time.Instant;

// Arayüz adım kartlarını bununla çizer (log = sonuç ya da hata sebebi)
public record StepResponse(
        Long id,
        StepType type,
        StepStatus status,
        int orderIndex,
        String log,
        Instant startedAt,
        Instant finishedAt
) {
    public static StepResponse from(PipelineStep step) {
        return new StepResponse(
                step.getId(),
                step.getType(),
                step.getStatus(),
                step.getOrderIndex(),
                step.getLog(),
                step.getStartedAt(),
                step.getFinishedAt()
        );
    }
}
