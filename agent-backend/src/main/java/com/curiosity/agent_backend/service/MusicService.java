package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Fon müziği seçimi. Müzikler tek seferlik üretilmiş kütüphaneden (assets/library/music) gelir;
 * video başına üretim yok. Kullanıcı seçmeden RENDER beklemede kalır (bkz. RenderHandler).
 * Öneri sırası: en az kullanılan önce, eşitlikte projeye göre döner (her video aynı müziği almasın).
 */
@Service
public class MusicService {
    public static final String NONE = "NONE";
    private static final Set<String> EXTENSIONS = Set.of(".mp3", ".wav", ".m4a", ".ogg", ".flac");

    private final VideoProjectRepository projects;
    private final OutputPaths paths;

    public MusicService(VideoProjectRepository projects, OutputPaths paths) {
        this.projects = projects;
        this.paths = paths;
    }

    public record Track(String name, long uses, boolean recommended) {}
    public record Options(String choice, List<Track> tracks) {}

    @Transactional(readOnly = true)
    public Options options(Long projectId) {
        var project = projects.findById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        var library = library();
        var uses = new HashMap<String, Long>();
        for (Object[] row : projects.countMusicChoices()) uses.put((String) row[0], (Long) row[1]);
        // Bu projenin kendi seçimi sayılmasın (seçtiği müzik "çok kullanılmış" görünmesin)
        if (project.getMusicChoice() != null) uses.merge(project.getMusicChoice(), -1L, Long::sum);
        int n = library.size();
        var ordered = new ArrayList<String>(library);
        ordered.sort(Comparator.<String>comparingLong(name -> uses.getOrDefault(name, 0L))
                .thenComparingLong(name -> Math.floorMod(library.indexOf(name) - project.getId(), Math.max(n, 1))));
        var tracks = new ArrayList<Track>();
        for (int i = 0; i < ordered.size(); i++) {
            var name = ordered.get(i);
            tracks.add(new Track(name, Math.max(uses.getOrDefault(name, 0L), 0L), i == 0));
        }
        return new Options(project.getMusicChoice(), tracks);
    }

    /** choice: kütüphanedeki dosya adı ya da NONE (müziksiz). Kurgu bittiyse yeniden kurgulanmalı. */
    @Transactional
    public VideoProject select(Long projectId, String choice) {
        var project = projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
        if (PipelineState.runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Müzik seçmek için önce durdur.");
        var value = choice == null ? "" : choice.strip();
        if (!NONE.equals(value) && !library().contains(value))
            throw new PipelineInputException("Kütüphanede böyle bir müzik yok: " + value);
        if (value.equals(project.getMusicChoice())) return project;
        project.setMusicChoice(value);
        // Müzik değişti: video yeniden kurgulanmalı, yayın paketi de onunla birlikte
        boolean rendered = project.getSteps().stream().anyMatch(s -> s.getType() == StepType.RENDER
                && (s.getStatus() == StepStatus.DONE || s.getStatus() == StepStatus.WAITING));
        if (rendered) PipelineState.invalidate(project, EnumSet.of(StepType.RENDER, StepType.PUBLISH, StepType.ARCHIVE));
        return project;
    }

    /** Arayüzde dinletmek için kütüphanedeki dosya (ad sadece listedekilerden biri olabilir). */
    public Optional<Path> file(String name) {
        if (name == null || !library().contains(name)) return Optional.empty();
        return Optional.of(Path.of(paths.musicLibraryDir(), name));
    }

    /** Kurguya verilecek tam yol; müziksizse null. */
    public String renderFile(VideoProject project) {
        var choice = project.getMusicChoice();
        return choice == null || NONE.equals(choice) ? null : Path.of(paths.musicLibraryDir(), choice).toString().replace('\\', '/');
    }

    List<String> library() {
        var dir = Path.of(paths.musicLibraryDir());
        if (!Files.isDirectory(dir)) return List.of();
        try (var files = Files.list(dir)) {
            return files.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(name -> EXTENSIONS.stream().anyMatch(name.toLowerCase(Locale.ROOT)::endsWith))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException("Müzik kütüphanesi okunamadı", ex);
        }
    }
}
