package com.curiosity.agent_backend.service;

import org.springframework.stereotype.Service;

import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Referans sesler (assets/voices): listele, dinlet, yeni ses yükle.
 * XTTS kaliteli klonlama için ~6 sn'den uzun, temiz, tek konuşmacılı WAV ister.
 * Dosyalar sadece assets/voices içine yazılır; eski sesler silinmez.
 */
@Service
public class VoiceService {
    public static final double MIN_SECONDS = 6;
    public static final double MAX_SECONDS = 60;
    public static final long MAX_BYTES = 50L * 1024 * 1024;
    private static final String NAME = "[a-z0-9]+(-[a-z0-9]+)*\\.wav";

    public record Voice(String file, double durationSeconds, long bytes) {}

    private final OutputPaths paths;

    public VoiceService(OutputPaths paths) {
        this.paths = paths;
    }

    public List<Voice> list() {
        var dir = dir();
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().matches(NAME))
                    .sorted().map(p -> new Voice(p.getFileName().toString(), durationOrZero(p), sizeOf(p))).toList();
        } catch (IOException ex) {
            throw new UncheckedIOException("Ses klasörü okunamadı", ex);
        }
    }

    public boolean exists(String file) {
        return path(file).filter(Files::isRegularFile).isPresent();
    }

    /** Dinletmek için; isim kuralına uymayan ya da klasör dışını gösteren istek boş döner. */
    public Optional<Path> path(String file) {
        if (file == null || !file.matches(NAME)) return Optional.empty();
        var target = dir().resolve(file).normalize();
        return target.startsWith(dir()) ? Optional.of(target) : Optional.empty();
    }

    /** Yeni referans ses; name verilmezse orijinal dosya adından türetilir. Aynı ad varsa -2, -3... eklenir. */
    public Voice upload(InputStream content, String originalName, String name, long size) {
        if (size > MAX_BYTES) throw new PipelineInputException("Ses dosyası en fazla 50 MB olabilir.");
        String base = name != null && !name.isBlank() ? name
                : originalName == null ? "voice" : originalName.replaceFirst("(?i)\\.wav$", "");
        if (originalName != null && !originalName.toLowerCase(Locale.ROOT).endsWith(".wav"))
            throw new PipelineInputException("Sadece WAV dosyası yüklenebilir.");
        String slug = Slugs.of(base);
        try {
            Files.createDirectories(dir());
            var tmp = Files.createTempFile(dir(), "upload-", ".tmp");
            try {
                Files.copy(content, tmp, StandardCopyOption.REPLACE_EXISTING);
                double seconds = duration(tmp);
                if (seconds < MIN_SECONDS || seconds > MAX_SECONDS)
                    throw new PipelineInputException(String.format(Locale.ROOT,
                            "Ses %.0f-%.0f sn arası olmalı (bu kayıt %.1f sn). En iyisi 10-30 sn temiz konuşma.",
                            MIN_SECONDS, MAX_SECONDS, seconds));
                var target = uniqueTarget(slug);
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                return new Voice(target.getFileName().toString(), seconds, Files.size(target));
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Ses kaydedilemedi", ex);
        }
    }

    private Path uniqueTarget(String slug) {
        var target = dir().resolve(slug + ".wav");
        for (int i = 2; Files.exists(target); i++) target = dir().resolve(slug + "-" + i + ".wav");
        return target;
    }

    // WAV başlığından süre (kare sayısı / kare hızı); WAV değilse kullanıcıya anlaşılır hata
    private static double duration(Path file) throws IOException {
        try {
            var format = AudioSystem.getAudioFileFormat(file.toFile());
            if (format.getFrameLength() <= 0 || format.getFormat().getFrameRate() <= 0)
                throw new PipelineInputException("WAV dosyasının süresi okunamadı.");
            return format.getFrameLength() / format.getFormat().getFrameRate();
        } catch (UnsupportedAudioFileException ex) {
            throw new PipelineInputException("Geçerli bir WAV dosyası değil (PCM WAV yükle).");
        }
    }

    private static double durationOrZero(Path file) {
        try {
            return Math.round(duration(file) * 10) / 10.0;
        } catch (IOException | RuntimeException ex) {
            return 0;
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            return 0;
        }
    }

    private Path dir() {
        return Path.of(paths.voicesDir()).toAbsolutePath().normalize();
    }
}
