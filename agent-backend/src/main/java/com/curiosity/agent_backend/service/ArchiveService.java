package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;

/**
 * Yayınlanan projeyi Drive arşivine taşır. Sıra bilerek böyle:
 * 1) kopyala + her dosyayı SHA-256 ile doğrula, 2) DB'deki yolları arşive çevir,
 * 3) ancak ondan sonra SSD'deki kopyayı sil. Herhangi bir adım başarısızsa
 * yerel dosyalara dokunulmaz.
 */
@Service
public class ArchiveService {
    private static final Logger log = LoggerFactory.getLogger(ArchiveService.class);

    public record Report(int files, long bytes, long freedBytes, String archiveDir, int notDeleted) {}

    private final OutputPaths paths;
    private final VideoProjectRepository projects;
    private final ScriptPartRepository parts;
    private final ScriptPartService partService;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public ArchiveService(OutputPaths paths, VideoProjectRepository projects, ScriptPartRepository parts,
                          ScriptPartService partService, TransactionTemplate tx, JsonMapper json) {
        this.paths = paths;
        this.projects = projects;
        this.parts = parts;
        this.partService = partService;
        this.tx = tx;
        this.json = json;
    }

    public Report archive(VideoProject project) {
        var root = Path.of(paths.archiveRoot());
        if (!Files.isDirectory(root))
            throw new PipelineInputException("Arşiv klasörüne ulaşılamıyor (" + paths.archiveRoot()
                    + "). Google Drive açık mı? Hiçbir dosya silinmedi.");
        var local = Path.of(paths.projectDirectory(project)).toAbsolutePath().normalize();
        var target = Path.of(paths.archiveDirectory(project)).toAbsolutePath().normalize();
        if (!Files.isDirectory(local)) {
            if (project.getArchiveDir() != null)
                return new Report(0, 0, 0, project.getArchiveDir(), 0); // daha önce arşivlenmiş
            throw new PipelineInputException("Proje klasörü bulunamadı: " + local);
        }

        writeScriptFiles(project, local);
        long localBytes = size(local);
        var files = archivable(local);
        long bytes = 0;
        for (var file : files) {
            var dest = target.resolve(local.relativize(file));
            copyVerified(file, dest);
            bytes += sizeOf(file);
        }

        // Kopyalar doğrulandı: yolları arşive çevir (bu adım başarısızsa yerel dosyalar kalır)
        tx.executeWithoutResult(status -> recordArchive(project.getId(), local, target));
        int notDeleted = deleteTree(local);
        return new Report(files.size(), bytes, localBytes, slashes(target), notDeleted);
    }

    // render/ (kurgu ara dosyaları) ve yarım kalmış .tmp dosyaları arşive gitmez
    private static List<Path> archivable(Path local) {
        var render = local.resolve(OutputPaths.RENDER);
        try (Stream<Path> walk = Files.walk(local)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> !p.startsWith(render))
                    .filter(p -> !p.getFileName().toString().endsWith(".tmp"))
                    .sorted().toList();
        } catch (IOException ex) {
            throw new UncheckedIOException("Proje klasörü okunamadı", ex);
        }
    }

    // Stok paketi de aynı doğrulamayla kopyalanır (StockService)
    static void copyVerified(Path source, Path dest) {
        try {
            String expected = sha256(source);
            // Yeniden çalıştırmada zaten doğru kopyalanmış dosyayı atla
            if (Files.isRegularFile(dest) && expected.equals(sha256(dest))) return;
            Files.createDirectories(dest.getParent());
            Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            if (!expected.equals(sha256(dest)))
                throw new IllegalStateException("Arşiv kopyası doğrulanamadı: " + dest.getFileName()
                        + ". SSD'deki dosyalar silinmedi.");
        } catch (IOException ex) {
            throw new UncheckedIOException("Arşive kopyalanamadı: " + source.getFileName(), ex);
        }
    }

    // Senaryo ve part'lar şimdiye kadar sadece DB'deydi; arşivde de dursun (ileride short çıkarmak için)
    private void writeScriptFiles(VideoProject project, Path local) {
        var dir = local.resolve("script");
        var all = parts.findByProjectIdOrderByOrderIndexAsc(project.getId());
        var imagesByPart = partService.imagesByPart(all);
        var partList = all.stream().map(p -> {
            var item = new LinkedHashMap<String, Object>();
            item.put("index", p.getOrderIndex());
            item.put("text", p.getText());
            item.put("audio", fileName(p.getAudioFile()));
            item.put("images", imagesByPart.get(p.getId()).stream().map(i -> {
                var image = new LinkedHashMap<String, Object>();
                image.put("index", i.getOrderIndex());
                image.put("prompt", i.getPrompt());
                image.put("file", fileName(i.getFile()));
                if (i.getVideoFile() != null) image.put("video", fileName(i.getVideoFile()));
                return image;
            }).toList());
            return item;
        }).toList();
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("script.md"), "# " + project.getTopic() + "\n\n"
                    + (project.getRawScript() == null ? "" : project.getRawScript()) + "\n");
            Files.writeString(dir.resolve("parts.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(partList));
        } catch (IOException ex) {
            throw new UncheckedIOException("Senaryo dosyaları yazılamadı", ex);
        }
    }

    private void recordArchive(Long projectId, Path local, Path target) {
        var project = projects.lockById(projectId).orElseThrow();
        project.setArchiveDir(slashes(target));
        project.setArchivedAt(Instant.now());
        var all = parts.findByProjectIdOrderByOrderIndexAsc(projectId);
        for (var part : all) part.setAudioFile(moveUnder(part.getAudioFile(), local, target));
        for (var list : partService.imagesByPart(all).values())
            for (var image : list) {
                var video = moveUnder(image.getVideoFile(), local, target);
                var model = image.getVideoModel();
                image.setFile(moveUnder(image.getFile(), local, target));   // klibi düşürür: geri yazılır
                image.setVideoFile(video);
                image.setVideoModel(model);
            }
        var thumbs = ThumbnailService.files(project).stream().map(f -> moveUnder(f, local, target)).toList();
        if (!thumbs.isEmpty()) project.setThumbnailFiles(String.join("\n", thumbs));
    }

    /** Yerel klasör altındaki bir yolu arşivdeki karşılığına çevirir; dışındaysa olduğu gibi bırakır. */
    static String moveUnder(String file, Path from, Path to) {
        if (file == null || file.isBlank()) return file;
        var path = Path.of(file).toAbsolutePath().normalize();
        return path.startsWith(from) ? slashes(to.resolve(from.relativize(path))) : file;
    }

    // Silinemeyen dosya sayısını döner (ör. o an açık olan bir dosya); arşiv zaten doğrulanmış durumda
    static int deleteTree(Path dir) {
        int failed = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (var p : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.delete(p);
                } catch (IOException ex) {
                    failed++;
                }
            }
        } catch (IOException ex) {
            failed++;
        }
        if (failed > 0) log.warn("Archive cleanup left {} entries in {}", failed, dir);
        return failed;
    }

    private static long size(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).mapToLong(ArchiveService::sizeOf).sum();
        } catch (IOException ex) {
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

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            var buffer = new byte[1 << 20];
            int read;
            while ((read = in.read(buffer)) > 0) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String fileName(String file) {
        return file == null ? null : Path.of(file).getFileName().toString();
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }
}
