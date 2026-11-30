package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * "Şimdi paylaşmayacağım": yayına hazır paket (video, kapak, başlık, açıklama, etiketler,
 * kontrol listesi) Drive'daki stok klasörüne kopyalanır; kullanıcı yükleyeceği zaman oradan
 * alır (telefondan da). PUBLISH adımı biter, ARCHIVE çalışabilir. Video yüklenip link
 * girilince stok kopyası silinir (arşivde tam kopya var).
 */
@Service
public class StockService {
    private static final Logger log = LoggerFactory.getLogger(StockService.class);

    private final OutputPaths paths;
    private final VideoProjectRepository projects;
    private final TransactionTemplate tx;

    public StockService(OutputPaths paths, VideoProjectRepository projects, TransactionTemplate tx) {
        this.paths = paths;
        this.projects = projects;
        this.tx = tx;
    }

    // Kopyalanacak paket; kontroller işlem içinde yapılır, uzun kopyalama işlem dışında
    private record Package(Path video, Path thumbnail, Path target, String title, String description, String tags) {}

    public VideoProject addToStock(Long projectId) {
        var pkg = tx.execute(status -> prepare(projectId));
        if (pkg == null) return projects.findById(projectId).orElseThrow(); // zaten stokta

        ArchiveService.copyVerified(pkg.video(), pkg.target().resolve("video.mp4"));
        ArchiveService.copyVerified(pkg.thumbnail(), pkg.target().resolve("thumbnail.jpg"));
        var checklist = pkg.video().resolveSibling(PublishHandler.CHECKLIST);
        if (Files.isRegularFile(checklist))
            ArchiveService.copyVerified(checklist, pkg.target().resolve(PublishHandler.CHECKLIST));
        write(pkg.target().resolve("baslik.txt"), pkg.title());
        write(pkg.target().resolve("aciklama.txt"), pkg.description());
        write(pkg.target().resolve("etiketler.txt"), pkg.tags());

        String dir = pkg.target().toString().replace('\\', '/');
        return tx.execute(status -> {
            var locked = projects.lockById(projectId).orElseThrow();
            locked.setStockDir(dir);
            locked.setStockedAt(Instant.now());
            var step = publishStep(locked);
            step.setStatus(StepStatus.DONE);
            step.setLog("Stoğa eklendi: " + dir + "\nVideo, kapak, başlık, açıklama ve etiketler orada.\n"
                    + "Yükleyince linki Yayın kartına gir; stok kopyası o zaman silinir.");
            step.setFinishedAt(Instant.now());
            PipelineState.refresh(locked);
            return locked;
        });
    }

    private Package prepare(Long projectId) {
        var project = projects.findById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        if (PipelineState.runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Önce durdur.");
        if (project.getYoutubeUrl() != null) throw new PipelineInputException("Video zaten yayınlandı.");
        if (project.getStockDir() != null) return null;
        if (publishStep(project).getStatus() != StepStatus.WAITING)
            throw new PipelineConflict("Önce Yayın adımını çalıştır; paket kontrolden geçmeli.");
        var meta = project.getMetadata();
        if (meta == null || meta.getTitle() == null) throw new PipelineInputException("Başlık/açıklama yok.");

        // Drive'daki CuriosityStudio klasörü yoksa (Drive kapalı) hiçbir şey yazılmaz
        var root = Path.of(paths.stockRoot());
        if (root.getParent() == null || !Files.isDirectory(root.getParent()))
            throw new PipelineInputException("Stok klasörüne ulaşılamıyor (" + root + "). Google Drive açık mı?");
        var video = Path.of(paths.finalVideo(project));
        var thumbnail = Path.of(paths.finalThumbnail(project));
        if (!Files.isRegularFile(video) || !Files.isRegularFile(thumbnail))
            throw new PipelineInputException("Video ya da kapak dosyası yok. Yayın adımını yeniden çalıştır.");
        return new Package(video, thumbnail, Path.of(paths.stockDirectory(project)).toAbsolutePath().normalize(),
                meta.getTitle(), meta.getDescription(), String.join(", ", meta.tagList()));
    }

    /** Yayınlanan videonun stok kopyası: kayıt kesinleşince silinir; silinemezse yerinde kalır. */
    void discardAfterCommit(String stockDir) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            discard(stockDir);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                discard(stockDir);
            }
        });
    }

    private void discard(String stockDir) {
        var dir = Path.of(stockDir).toAbsolutePath().normalize();
        // Sadece stok kökünün içindeki klasör silinir
        if (!dir.startsWith(Path.of(paths.stockRoot()).toAbsolutePath().normalize()) || !Files.isDirectory(dir)) return;
        int left = ArchiveService.deleteTree(dir);
        if (left > 0) log.warn("Stok klasörü tamamen silinemedi: {} dosya kaldı", left);
    }

    private static com.curiosity.agent_backend.domain.PipelineStep publishStep(VideoProject project) {
        return project.getSteps().stream().filter(s -> s.getType() == StepType.PUBLISH).findFirst().orElseThrow();
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text == null ? "" : text);
        } catch (IOException ex) {
            throw new UncheckedIOException("Stok dosyası yazılamadı: " + file.getFileName(), ex);
        }
    }
}
