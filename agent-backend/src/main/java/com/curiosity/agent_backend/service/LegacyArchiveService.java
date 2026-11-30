package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Sisteme gelmeden önce arşive taşınan (DB'de projesi olmayan) videoları listeler.
 * Arşiv Drive'da olduğu için tarama sonucu kısa süre önbellekte tutulur.
 * Sadece OKUR; arşive hiçbir şey yazmaz.
 */
@Service
public class LegacyArchiveService {
    private static final Pattern FOLDER = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})_([a-z0-9-]+)$");
    private static final long CACHE_MILLIS = 5 * 60 * 1000;

    public record LegacyVideo(String id, String title, String channel, String format, LocalDate date,
                              boolean hasVideo, boolean hasThumbnail) {}

    private final OutputPaths paths;
    private final VideoProjectRepository projects;
    private final JsonMapper json;
    private volatile List<LegacyVideo> cache;
    private volatile long cachedAt;

    public LegacyArchiveService(OutputPaths paths, VideoProjectRepository projects, JsonMapper json) {
        this.paths = paths;
        this.projects = projects;
        this.json = json;
    }

    public List<LegacyVideo> list() {
        if (cache != null && System.currentTimeMillis() - cachedAt < CACHE_MILLIS) return withoutOwned(cache);
        var root = root();
        var found = new ArrayList<LegacyVideo>();
        if (Files.isDirectory(root)) {
            // Yapı: {kanal}/{long|shorts}/{yyyy-mm-dd}_{slug}
            for (var channel : dirs(root))
                for (var format : dirs(channel))
                    for (var folder : dirs(format)) {
                        var m = FOLDER.matcher(folder.getFileName().toString());
                        if (!m.matches()) continue;
                        var finalDir = folder.resolve("final");
                        found.add(new LegacyVideo(slashes(root.relativize(folder)), title(finalDir, m.group(2)),
                                channel.getFileName().toString(), format.getFileName().toString(),
                                LocalDate.parse(m.group(1)), Files.isRegularFile(finalDir.resolve("video.mp4")),
                                thumbnail(finalDir).isPresent()));
                    }
        }
        found.sort(Comparator.comparing(LegacyVideo::date).reversed());
        cache = List.copyOf(found);
        cachedAt = System.currentTimeMillis();
        return withoutOwned(cache);
    }

    /** Eski videonun final dosyası; id arşiv köküne göre göreli yol (yol kaçışı engellenir). */
    public Optional<Path> file(String id, String kind) {
        var root = root();
        var folder = root.resolve(id).normalize();
        if (!folder.startsWith(root) || root.relativize(folder).getNameCount() != 3) return Optional.empty();
        var finalDir = folder.resolve("final");
        return switch (kind) {
            case "video" -> Optional.of(finalDir.resolve("video.mp4")).filter(Files::isRegularFile);
            case "thumbnail" -> thumbnail(finalDir);
            default -> Optional.empty();
        };
    }

    // Sistemin kendi arşivlediği projeler zaten galeride proje olarak görünür
    private List<LegacyVideo> withoutOwned(List<LegacyVideo> all) {
        var root = root();
        Set<String> owned = projects.findAll().stream().map(p -> p.getArchiveDir())
                .filter(d -> d != null).map(d -> slashes(Path.of(d).toAbsolutePath().normalize()))
                .collect(Collectors.toSet());
        return all.stream().filter(v -> !owned.contains(slashes(root.resolve(v.id()).normalize()))).toList();
    }

    private String title(Path finalDir, String slug) {
        var file = finalDir.resolve("metadata.json");
        if (Files.isRegularFile(file)) {
            try {
                var node = json.readTree(Files.readString(file));
                var title = node.path("title").asString("");
                if (!title.isBlank()) return title;
            } catch (IOException | RuntimeException ignored) {
                // bozuk metadata: klasör adından başlık türet
            }
        }
        var words = slug.replace('-', ' ');
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static Optional<Path> thumbnail(Path finalDir) {
        for (var name : List.of("thumbnail.jpg", "thumbnail.png"))
            if (Files.isRegularFile(finalDir.resolve(name))) return Optional.of(finalDir.resolve(name));
        return Optional.empty();
    }

    private Path root() {
        return Path.of(paths.archiveRoot()).toAbsolutePath().normalize();
    }

    private static List<Path> dirs(Path parent) {
        try (Stream<Path> list = Files.list(parent)) {
            return list.filter(Files::isDirectory).sorted().toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }
}
