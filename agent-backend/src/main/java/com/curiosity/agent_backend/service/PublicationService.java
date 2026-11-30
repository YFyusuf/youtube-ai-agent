package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.regex.Pattern;

/** Kullanıcı videoyu yükledi: linki kaydet, PUBLISH adımını bitir. */
@Service
public class PublicationService {
    // youtube.com/watch?v=ID, youtu.be/ID, youtube.com/shorts/ID (ID: 11 karakter)
    private static final Pattern YOUTUBE = Pattern.compile(
            "^https?://(www\\.|m\\.)?(youtube\\.com/(watch\\?v=|shorts/)|youtu\\.be/)[A-Za-z0-9_-]{11}([?&#].*)?$");
    private static final Pattern INSTAGRAM = Pattern.compile(
            "^https?://(www\\.)?instagram\\.com/(reel|reels|p)/[A-Za-z0-9_-]+/?([?#].*)?$");

    private final VideoProjectRepository projects;
    private final StockService stock;

    public PublicationService(VideoProjectRepository projects, StockService stock) {
        this.projects = projects;
        this.stock = stock;
    }

    @Transactional
    public VideoProject markPublished(Long projectId, String youtubeUrl, String instagramUrl) {
        var project = projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        if (PipelineState.runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Önce durdur.");
        var step = project.getSteps().stream().filter(s -> s.getType() == StepType.PUBLISH).findFirst().orElseThrow();
        if (step.getStatus() != StepStatus.WAITING && step.getStatus() != StepStatus.DONE)
            throw new PipelineConflict("Önce Yayın adımını çalıştır; paket kontrolden geçmeli.");
        String youtube = youtubeUrl == null ? "" : youtubeUrl.strip();
        if (!YOUTUBE.matcher(youtube).matches())
            throw new PipelineInputException("Geçerli bir YouTube video linki gir (youtube.com/watch?v=..., youtu.be/... ya da /shorts/...).");
        String instagram = instagramUrl == null || instagramUrl.isBlank() ? null : instagramUrl.strip();
        if (instagram != null && !INSTAGRAM.matcher(instagram).matches())
            throw new PipelineInputException("Instagram linki instagram.com/reel/... biçiminde olmalı.");

        project.setYoutubeUrl(youtube);
        project.setInstagramUrl(instagram);
        project.setPublishedAt(Instant.now());
        // Stoktaydı: yüklendi, stok kopyası artık gereksiz (arşivde tam kopya var). Kayıt kesinleşince silinir.
        if (project.getStockDir() != null) {
            stock.discardAfterCommit(project.getStockDir());
            project.setStockDir(null);
        }
        step.setStatus(StepStatus.DONE);
        step.setLog("Yayınlandı: " + youtube + (instagram != null ? "\nInstagram: " + instagram : ""));
        step.setFinishedAt(Instant.now());
        PipelineState.refresh(project);
        return project;
    }
}
