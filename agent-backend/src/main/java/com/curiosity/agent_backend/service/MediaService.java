package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.*;
import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.PartImageRepository;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;

import static com.curiosity.agent_backend.service.PipelineStepHandler.Result;

/** Bölüm sesleri (VOICE) ve bölüm görselleri (IMAGES): toplu üretim, tek dosya yeniden üretimi. */
@Service
public class MediaService {
    private static final Logger log = LoggerFactory.getLogger(MediaService.class);
    private final AgentGateway agent;
    private final OutputPaths paths;
    private final ScriptPartRepository parts;
    private final PartImageRepository images;
    private final ScriptPartService partService;
    private final PipelineState state;

    public MediaService(AgentGateway agent, OutputPaths paths, ScriptPartRepository parts, PartImageRepository images,
                        ScriptPartService partService, PipelineState state) {
        this.agent = agent;
        this.paths = paths;
        this.parts = parts;
        this.images = images;
        this.partService = partService;
        this.state = state;
    }

    Result generate(VideoProject project, StepType type) {
        var batch = parts.findCurrentParts(project.getId());
        if (batch.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        return type == StepType.VOICE ? generateVoices(project, batch) : generateImages(project, batch);
    }

    private Result generateVoices(VideoProject project, java.util.List<ScriptPart> batch) {
        String directory = paths.directory(project, OutputPaths.AUDIO);
        batch.forEach(part -> ScriptPartService.validateText(part.getText()));
        int ready = 0;
        for (var part : batch) {
            try {
                writeAudio(part, project, directory, part.getAudioFile());
                ready++;
            } catch (AgentException ex) {
                return Result.failed("Part " + part.getOrderIndex() + ": " + ex.getMessage()
                        + " Hazır part: " + ready + ".");
            }
        }
        return Result.done(ready + " bölümün sesi hazır.");
    }

    private Result generateImages(VideoProject project, java.util.List<ScriptPart> batch) {
        var byPart = partService.imagesByPart(batch);
        for (var part : batch) {
            var list = byPart.get(part.getId());
            if (list.isEmpty() || list.stream().anyMatch(i -> !ready(i)))
                throw new PipelineInputException("Part " + part.getOrderIndex()
                        + ": görsel komutu eksik. Önce VISUAL_PROMPTS çalıştırılmalı.");
        }
        String directory = paths.directory(project, OutputPaths.IMAGES);
        // Bu videoda kullanılan Pexels fotoğrafları tekrar gelmesin
        var used = new java.util.ArrayList<String>(byPart.values().stream().flatMap(java.util.List::stream)
                .map(PartImage::getStockId).filter(java.util.Objects::nonNull).toList());
        int ready = 0;
        for (var part : batch) {
            for (var image : byPart.get(part.getId())) {
                try {
                    writeImage(image, part, project, directory, image.getFile(), used);
                    ready++;
                } catch (AgentException ex) {
                    return Result.failed("Part " + part.getOrderIndex() + " görsel " + image.getOrderIndex() + ": "
                            + ex.getMessage() + " Hazır görsel: " + ready + ".");
                }
            }
        }
        return Result.done(ready + " görsel hazır (" + batch.size() + " bölüm).");
    }

    /** Tek bölümün sesini yeniden üretir. */
    public ScriptPart regenerateAudio(Long partId) {
        return single(partId, StepType.VOICE, () -> {
            var part = parts.findWithProjectById(partId).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
            ScriptPartService.validateText(part.getText());
            var project = part.getProject(); // findWithProjectById ile yüklü
            return writeAudio(part, project, paths.directory(project, OutputPaths.AUDIO), null);
        });
    }

    /** Tek görseli yeniden üretir. */
    public PartImage regenerateImage(Long imageId) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        return single(partId, StepType.IMAGES, () -> {
            var image = images.findWithPartById(imageId).orElseThrow();
            if (image.isUpload())
                throw new PipelineInputException("Bu senin yüklediğin görsel; değiştirmek için yeni görsel yükle.");
            if (!ready(image))
                throw new PipelineInputException("Görsel komutu boş. Önce komutu yaz ya da VISUAL_PROMPTS çalıştır.");
            var part = image.getPart();
            var project = part.getProject();
            // Gerçek fotoğrafta "başka görsel": şu anki ve videodaki diğer fotoğraflar atlanır
            var used = new java.util.ArrayList<String>(partService.imagesByPart(partService.getParts(project.getId()))
                    .values().stream().flatMap(java.util.List::stream)
                    .map(PartImage::getStockId).filter(java.util.Objects::nonNull).toList());
            return writeImage(image, part, project, paths.directory(project, OutputPaths.IMAGES), null, used);
        });
    }

    // Tek dosya üretimi adımı kilitler; başarısız olursa adımın önceki durumu korunur
    private <T> T single(Long partId, StepType type, Supplier<T> work) {
        var run = state.startPart(partId, type);
        T result;
        try {
            result = work.get();
        } catch (RuntimeException | Error failure) {
            try {
                state.releasePart(run, false);
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
                log.error("Part release failed part={} step={} exception={}",
                        partId, run.stepId(), cleanupFailure.getClass().getName());
            }
            log.warn("Part regeneration failed part={} type={} exception={}", partId, type, failure.getClass().getName());
            throw failure;
        }
        state.releasePart(run, true);
        return result;
    }

    /** Bölümün ses dosyası; yoksa ya da çalışma alanı dışındaysa boş. */
    public Optional<Path> audioFile(Long partId) {
        var part = parts.findById(partId).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
        return safe(part.getAudioFile());
    }

    /** Görselin dosyası; yoksa ya da çalışma alanı dışındaysa boş. */
    public Optional<Path> imageFile(Long imageId) {
        var image = images.findById(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        return safe(image.getFile());
    }

    private Optional<Path> safe(String file) {
        if (file == null || file.isBlank()) return Optional.empty();
        var path = Path.of(file);
        return paths.isInsideWorkspace(path) && Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
    }

    // Proje ayrıca verilir: toplu üretimde part.getProject() yüklenmemiş (lazy) olabilir
    private ScriptPart writeAudio(ScriptPart part, VideoProject project, String directory, String cachedFile) {
        var result = agent.generateTts(part.getText(), paths.voiceFile(project.getChannel()),
                directory, part.getOrderIndex(), cachedFile);
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        if (result.file().equals(cachedFile)) return part;
        part.setAudioFile(result.file());
        return parts.save(part);
    }

    /** Kendi görselini yükle (JPG/PNG): vuruşun/bölümün görseli bununla değişir, kurgu yeniden gerekir. */
    public PartImage uploadImage(Long imageId, java.io.InputStream content, String originalName, long size) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        if (size > 20L * 1024 * 1024) throw new PipelineInputException("Görsel en fazla 20 MB olabilir.");
        String name = originalName == null ? "" : originalName.toLowerCase(java.util.Locale.ROOT);
        String ext = name.endsWith(".png") ? "png" : name.endsWith(".jpg") || name.endsWith(".jpeg") ? "jpg" : null;
        if (ext == null) throw new PipelineInputException("Sadece JPG ya da PNG yüklenebilir.");
        return single(partId, StepType.IMAGES, () -> {
            var image = images.findWithPartById(imageId).orElseThrow();
            var part = image.getPart();
            var dir = Path.of(paths.directory(part.getProject(), OutputPaths.IMAGES));
            try {
                Files.createDirectories(dir);
                var tmp = Files.createTempFile(dir, "upload-", ".tmp");
                try {
                    Files.copy(content, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    if (javax.imageio.ImageIO.read(tmp.toFile()) == null)
                        throw new PipelineInputException("Dosya okunabilir bir görsel değil.");
                    // Her yüklemede yeni ad: tarayıcı/kurgu önbelleği eski görseli göstermesin
                    var target = dir.resolve(String.format(java.util.Locale.ROOT, "part-%02d-%02d-upload-%d.%s",
                            part.getOrderIndex(), image.getOrderIndex(), System.currentTimeMillis(), ext));
                    Files.move(tmp, target);
                    image.setFile(target.toString().replace('\\', '/'));
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException("Görsel kaydedilemedi", ex);
            }
            image.setSource("UPLOAD");
            image.setStockId(null);
            image.setCredit("Kendi görselin");
            image.setManualPrompt(true);
            return images.save(image);
        });
    }

    // Görsel üretilebilir mi: yapay -> komut, gerçek -> sorgu, yüklenen -> dosya
    private static boolean ready(PartImage image) {
        if (image.isUpload()) return image.getFile() != null;
        if (image.isStock()) return image.getQuery() != null && !image.getQuery().isBlank();
        return image.getPrompt() != null && !image.getPrompt().isBlank();
    }

    private PartImage writeImage(PartImage image, ScriptPart part, VideoProject project, String directory,
                                 String cachedFile, java.util.List<String> used) {
        if (image.isUpload()) return image;      // kullanıcının görseli olduğu gibi kalır
        if (image.isStock()) {
            var exclude = new java.util.ArrayList<>(used);
            if (cachedFile == null && image.getStockId() != null) exclude.add(image.getStockId()); // başka fotoğraf
            var stock = agent.stockImage(image.getQuery(), directory, part.getOrderIndex(), image.getOrderIndex(),
                    exclude, cachedFile);
            if (stock == null || stock.file() == null || stock.file().isBlank()) throw new AgentException();
            if (stock.file().equals(cachedFile)) return image;
            image.setFile(stock.file());
            image.setStockId(stock.stockId());
            image.setCredit(stock.credit());
            if (stock.stockId() != null) used.add(stock.stockId());
            return images.save(image);
        }
        var result = agent.generateImage(image.getPrompt(), directory, part.getOrderIndex(), cachedFile,
                project.getFormat().name(), image.getOrderIndex(), AgentGateway.ChannelProfile.from(project.getChannel()));
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        if (result.file().equals(cachedFile)) return image;
        image.setFile(result.file());
        return images.save(image);
    }
}
