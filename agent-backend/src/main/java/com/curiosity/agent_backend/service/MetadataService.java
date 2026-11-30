package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoMetadata;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Metadata'nın tek sahibi: DB'ye yazar ve yayın/arşiv adımları için
 * final/metadata.json dosyasını güncel tutar.
 */
@Service
public class MetadataService {
    private final VideoProjectRepository projects;
    private final OutputPaths paths;
    private final JsonMapper json;

    public MetadataService(VideoProjectRepository projects, OutputPaths paths, JsonMapper json) {
        this.projects = projects;
        this.paths = paths;
        this.json = json;
    }

    /** METADATA adımının ürettiği sonucu kaydet (ilk aday seçili gelir). */
    @Transactional
    public void store(Long projectId, VideoMetadata metadata) {
        var project = lock(projectId);
        project.setMetadata(metadata);
        writeFile(project);
    }

    /** Kullanıcının seçtiği/düzelttiği başlık, açıklama, etiketler. */
    @Transactional
    public VideoProject update(Long projectId, String title, String description, List<String> tags) {
        var project = lock(projectId);
        if (PipelineState.runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Metadata'yı düzenlemek için önce durdur.");
        if (project.getMetadata() == null)
            throw new PipelineInputException("Önce METADATA adımı çalışmalı.");
        var cleanTags = tags == null ? List.<String>of()
                : tags.stream().map(String::strip).filter(t -> !t.isEmpty()).distinct().toList();
        validate(title, description, cleanTags);
        project.setMetadata(new VideoMetadata(title.strip(), project.getMetadata().titleOptionList(),
                description.strip(), cleanTags));
        // Başlık değişince kapak ve yayın paketi yeniden üretilmeli
        PipelineState.invalidate(project, EnumSet.of(StepType.THUMBNAIL, StepType.PUBLISH, StepType.ARCHIVE));
        writeFile(project);
        return project;
    }

    static void validate(String title, String description, List<String> tags) {
        if (title == null || title.isBlank() || title.strip().length() > VideoMetadata.TITLE_MAX)
            throw new PipelineInputException("Başlık boş olamaz ve en fazla " + VideoMetadata.TITLE_MAX + " karakter olabilir.");
        if (description == null || description.strip().length() > VideoMetadata.DESCRIPTION_MAX)
            throw new PipelineInputException("Açıklama en fazla " + VideoMetadata.DESCRIPTION_MAX + " karakter olabilir.");
        if (String.join(",", tags).length() > VideoMetadata.TAGS_TOTAL_MAX)
            throw new PipelineInputException("Etiketlerin toplamı en fazla " + VideoMetadata.TAGS_TOTAL_MAX + " karakter olabilir.");
        if (tags.stream().anyMatch(t -> t.contains(",") || t.contains("<") || t.contains(">")))
            throw new PipelineInputException("Etiketlerde virgül ve < > kullanılamaz.");
    }

    private VideoProject lock(Long projectId) {
        return projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
    }

    // Önce geçici dosyaya yaz, sonra taşı: yarım dosya kalmasın
    private void writeFile(VideoProject project) {
        var meta = project.getMetadata();
        var content = new LinkedHashMap<String, Object>();
        content.put("title", meta.getTitle());
        content.put("titleOptions", meta.titleOptionList());
        content.put("description", meta.getDescription());
        content.put("tags", meta.tagList());
        var file = Path.of(paths.metadataFile(project));
        try {
            Files.createDirectories(file.getParent());
            var tmp = file.resolveSibling("metadata.json.tmp");
            Files.writeString(tmp, json.writerWithDefaultPrettyPrinter().writeValueAsString(content));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new UncheckedIOException("metadata.json yazılamadı", ex);
        }
    }
}
