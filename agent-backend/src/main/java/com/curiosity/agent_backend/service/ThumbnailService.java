package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/** Kapak adaylarının sahibi: seçilen aday her zaman final/thumbnail.jpg'dedir. */
@Service
public class ThumbnailService {
    private final VideoProjectRepository projects;
    private final OutputPaths paths;

    public ThumbnailService(VideoProjectRepository projects, OutputPaths paths) {
        this.projects = projects;
        this.paths = paths;
    }

    /** THUMBNAIL adımının adaylarını kaydet; ilki seçili gelir. */
    @Transactional
    public void store(Long projectId, List<String> files) {
        if (files.isEmpty()) throw new PipelineInputException("Kapak adayı üretilmedi.");
        var project = lock(projectId);
        project.setThumbnailFiles(String.join("\n", files));
        project.setThumbnailSelected(1);
        publish(project);
    }

    /** Kullanıcı başka bir adayı seçti. */
    @Transactional
    public VideoProject select(Long projectId, int index) {
        var project = lock(projectId);
        if (PipelineState.runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Kapak seçmek için önce durdur.");
        if (index < 1 || index > files(project).size())
            throw new PipelineInputException("Böyle bir kapak adayı yok: " + index);
        project.setThumbnailSelected(index);
        publish(project);
        // Kapak değişince yayın paketi yeniden hazırlanmalı
        PipelineState.invalidate(project, EnumSet.of(StepType.PUBLISH, StepType.ARCHIVE));
        return project;
    }

    /** Arayüzde göstermek için n. aday (1'den başlar); çalışma alanı dışındaysa boş. */
    @Transactional(readOnly = true)
    public Optional<Path> candidate(Long projectId, int index) {
        var project = projects.findById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        var list = files(project);
        if (index < 1 || index > list.size()) return Optional.empty();
        var file = Path.of(list.get(index - 1));
        return paths.isInsideWorkspace(file) && Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    public static List<String> files(VideoProject project) {
        var value = project.getThumbnailFiles();
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split("\n")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private VideoProject lock(Long projectId) {
        return projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
    }

    // Seçili adayı final/thumbnail.jpg'ye kopyala (geçici dosya + taşıma: yarım dosya kalmaz)
    private void publish(VideoProject project) {
        var source = Path.of(files(project).get(project.getThumbnailSelected() - 1));
        var target = Path.of(paths.finalThumbnail(project));
        try {
            Files.createDirectories(target.getParent());
            var tmp = target.resolveSibling("thumbnail.jpg.tmp");
            Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new UncheckedIOException("Kapak final klasörüne kopyalanamadı", ex);
        }
    }
}
