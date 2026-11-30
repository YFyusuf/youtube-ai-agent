package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;

import java.time.Instant;
import java.util.Comparator;

/** Liste/galeri kartı: projenin nerede olduğunu tek bakışta anlatan özet. */
public record ProjectResponse(
        Long id,
        String topic,
        String title,             // metadata başlığı (yoksa null)
        String channelName,
        VideoFormat format,
        StepStatus overallStatus,
        RunState runState,
        StepType currentStep,     // ilk bitmemiş adım (hepsi bittiyse null)
        StepStatus currentStatus, // o adımın durumu
        String youtubeUrl,
        boolean archived,
        boolean stocked,          // paket stokta, video henüz yüklenmedi
        Long sourceProjectId,     // uzun videodan türetilmiş Short ise kaynak
        Instant createdAt,
        int stepCount
) {
    public static ProjectResponse from(VideoProject project) {
        var current = project.getSteps().stream()
                .filter(s -> s.getStatus() != StepStatus.DONE && s.getStatus() != StepStatus.SKIPPED)
                .min(Comparator.comparingInt(PipelineStep::getOrderIndex));
        var metadata = project.getMetadata();
        return new ProjectResponse(
                project.getId(),
                project.getTopic(),
                metadata == null ? null : metadata.getTitle(),
                project.getChannel() == null ? null : project.getChannel().getName(),
                project.getFormat(),
                project.getOverallStatus(),
                project.getRunState() == null ? RunState.IDLE : project.getRunState(),
                current.map(PipelineStep::getType).orElse(null),
                current.map(PipelineStep::getStatus).orElse(null),
                project.getYoutubeUrl(),
                project.getArchiveDir() != null,
                project.getStockDir() != null,
                project.getSourceProjectId(),
                project.getCreatedAt(),
                project.getSteps().size()
        );
    }
}
