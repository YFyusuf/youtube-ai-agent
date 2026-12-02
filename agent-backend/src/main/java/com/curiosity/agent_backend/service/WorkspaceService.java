package com.curiosity.agent_backend.service;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Ayarlar ekranı için çalışma alanı özeti: klasörler ve kurgunun kullandığı
 * varlıklar (müzik, kapak fontu, kanal outro'su) yerinde mi. Sadece okur.
 */
@Service
public class WorkspaceService {
    public record Outro(String channelSlug, boolean image, int voices) {}

    public record Summary(String baseDir, String archiveDir, boolean archiveAvailable,
                          int voices, int musicTracks, String thumbnailFont, List<Outro> outros) {}

    private final OutputPaths paths;
    private final ChannelService channels;
    private final VoiceService voices;

    public WorkspaceService(OutputPaths paths, ChannelService channels, VoiceService voices) {
        this.paths = paths;
        this.channels = channels;
        this.voices = voices;
    }

    public Summary summary() {
        var outros = channels.list().stream().map(c -> {
            var brand = Path.of(paths.brandDir(c));
            return new Outro(c.getSlug(), Files.isRegularFile(brand.resolve("outro.png")),
                    files(brand, n -> n.startsWith("outro-voice-") && n.endsWith(".wav")).size());
        }).toList();
        return new Summary(paths.baseDir(), paths.archiveRoot(), Files.isDirectory(Path.of(paths.archiveRoot())),
                voices.list().size(), files(Path.of(paths.musicLibraryDir()), WorkspaceService::isAudio).size(),
                thumbnailFont(), outros);
    }

    // thumbnail.py ile aynı sıra: thumbnail.ttf > klasördeki ilk font > (yoksa) Impact
    private String thumbnailFont() {
        var fonts = files(Path.of(paths.fontsDir()), n -> n.endsWith(".ttf") || n.endsWith(".otf"));
        if (fonts.contains("thumbnail.ttf")) return "thumbnail.ttf";
        return fonts.isEmpty() ? null : fonts.getFirst();
    }

    private static boolean isAudio(String name) {
        return name.endsWith(".mp3") || name.endsWith(".wav") || name.endsWith(".m4a")
                || name.endsWith(".ogg") || name.endsWith(".flac");
    }

    private static List<String> files(Path dir, Predicate<String> filter) {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> list = Files.list(dir)) {
            return list.filter(Files::isRegularFile).map(p -> p.getFileName().toString())
                    .filter(n -> filter.test(n.toLowerCase(Locale.ROOT))).sorted().toList();
        } catch (IOException ex) {
            return List.of();
        }
    }
}
