package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.PipelineMode;
import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.service.ThumbnailService;

import java.time.Instant;
import java.util.List;

public record ProjectDetailResponse(
        Long id,
        String topic,
        String folderName,
        ChannelResponse channel,
        VideoFormat format,
        String directory, // projenin diskteki kök klasörü
        PipelineMode mode,
        RunState runState,
        boolean stopRequested,
        MetadataResponse metadata, // METADATA adımı çalışmadıysa null
        int thumbnailCount,        // kapak adayı sayısı (0: henüz yok)
        Integer thumbnailSelected, // seçili aday (1'den başlar)
        String youtubeUrl,
        String instagramUrl,
        Instant publishedAt,
        String archiveDir,         // doluysa proje Drive'a taşındı
        String stockDir,           // doluysa paket stokta, video henüz yüklenmedi
        Long sourceProjectId,      // uzun videodan türetilmiş Short ise kaynak proje
        String shortAngle,         // türetilmiş Short'un odaklandığı an
        String musicChoice,        // fon müziği: null = seçilmedi, NONE = müziksiz, aksi hâlde dosya adı
        Long seriesId,             // dizi bölümüyse dizi ve bölüm numarası
        Integer episodeNumber,
        StepStatus overallStatus,
        Instant createdAt,
        List<StepResponse> steps
) {
    public static ProjectDetailResponse from(VideoProject project, String directory) {
        List<StepResponse> stepList = project.getSteps().stream()
                .map(StepResponse::from)
                .toList();

        return new ProjectDetailResponse(
                project.getId(),
                project.getTopic(),
                project.getFolderName(),
                project.getChannel() == null ? null : ChannelResponse.from(project.getChannel()),
                project.getFormat(),
                directory,
                project.getMode() == null ? PipelineMode.HYBRID : project.getMode(),
                project.getRunState() == null ? RunState.IDLE : project.getRunState(),
                project.isStopRequested(),
                MetadataResponse.from(project.getMetadata()),
                ThumbnailService.files(project).size(),
                project.getThumbnailSelected(),
                project.getYoutubeUrl(),
                project.getInstagramUrl(),
                project.getPublishedAt(),
                project.getArchiveDir(),
                project.getStockDir(),
                project.getSourceProjectId(),
                project.getShortAngle(),
                project.getMusicChoice(),
                project.getSeriesId(),
                project.getEpisodeNumber(),
                project.getOverallStatus(),
                project.getCreatedAt(),
                stepList
        );
    }
}
