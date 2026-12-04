package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.repository.PartImageRepository;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * Videoyu (projeyi) siler: veritabanı kaydı (adımlar, bölümler, görseller) ve SSD'deki proje klasörü.
 * Drive arşivine ve stok klasörüne DOKUNMAZ (yayınlanmış/paylaşılmayı bekleyen paket kaybolmasın).
 * Çalışan proje silinmez. Bu videodan türetilmiş Short'lar kalır, sadece kaynak bağı kopar.
 */
@Service
public class ProjectDeletionService {
    private static final Logger log = LoggerFactory.getLogger(ProjectDeletionService.class);
    private final VideoProjectRepository projects;
    private final ScriptPartRepository parts;
    private final PartImageRepository images;
    private final OutputPaths paths;
    private final TransactionTemplate tx;

    public ProjectDeletionService(VideoProjectRepository projects, ScriptPartRepository parts,
                                  PartImageRepository images, OutputPaths paths, TransactionTemplate tx) {
        this.projects = projects;
        this.parts = parts;
        this.images = images;
        this.paths = paths;
        this.tx = tx;
    }

    /** Silinen yerel klasör (yoksa null). Dosyalar ancak kayıt silindikten (işlem kesinleştikten) sonra silinir. */
    public String delete(Long projectId) {
        Path folder = tx.execute(status -> deleteRecord(projectId));
        if (folder == null || !Files.isDirectory(folder)) return null;
        try (var walk = Files.walk(folder)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        } catch (IOException ex) {
            // Kayıt silindi; kalan dosyalar elle silinebilir (kullanıcıya yol söylenir)
            log.warn("Project folder could not be removed folder={} exception={}", folder, ex.getClass().getSimpleName());
            throw new PipelineConflict("Video silindi ama klasörü tamamen silinemedi (bir dosya açık olabilir): " + folder);
        }
        return folder.toString().replace('\\', '/');
    }

    private Path deleteRecord(Long projectId) {
        var project = projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        PipelineState.requireIdle(project);
        if (project.getRunState() == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Silmek için önce durdur.");
        Path folder = localFolder(project);
        // Bu videodan türetilmiş Short'lar silinmez; kaynak bağı kopar
        for (var derived : projects.findBySourceProjectIdOrderByCreatedAtAsc(projectId)) derived.setSourceProjectId(null);
        images.deleteByProject(projectId);
        parts.deleteAll(parts.findByProjectIdOrderByOrderIndexAsc(projectId));
        projects.delete(project);   // adımlar cascade ile gider
        return folder;
    }

    // Sadece çalışma alanındaki projects/ altında ve başka projeyle paylaşılmayan klasör silinir
    private Path localFolder(com.curiosity.agent_backend.domain.VideoProject project) {
        String dir;
        try {
            dir = paths.projectDirectory(project);
        } catch (PipelineInputException ex) {
            return null;
        }
        var folder = Path.of(dir).toAbsolutePath().normalize();
        var root = Path.of(paths.projectsRoot()).toAbsolutePath().normalize();
        if (!folder.startsWith(root) || folder.equals(root)) return null;
        boolean shared = projects.findAll().stream().anyMatch(other -> !other.getId().equals(project.getId())
                && other.getFolderName() != null && sameFolder(other, folder));
        return shared ? null : folder;
    }

    private boolean sameFolder(com.curiosity.agent_backend.domain.VideoProject other, Path folder) {
        try {
            return Path.of(paths.projectDirectory(other)).toAbsolutePath().normalize().equals(folder);
        } catch (PipelineInputException ex) {
            return false;
        }
    }
}
