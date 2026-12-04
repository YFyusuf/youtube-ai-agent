package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.*;
import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.PartImageRepository;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import com.curiosity.agent_backend.repository.SeriesCharacterRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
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
    private final SeriesCharacterRepository characters;

    public MediaService(AgentGateway agent, OutputPaths paths, ScriptPartRepository parts, PartImageRepository images,
                        ScriptPartService partService, PipelineState state, SeriesCharacterRepository characters) {
        this.agent = agent;
        this.paths = paths;
        this.parts = parts;
        this.images = images;
        this.partService = partService;
        this.state = state;
        this.characters = characters;
    }

    /**
     * Dizi bölümünde görsel komutlarında geçen karakterlerin onaylı görselleri ([ETİKET] → kart); dizi dışında boş.
     * Sahnede geçen bir karakterin onaylı görseli yoksa görsel üretimi hiç başlamaz (tutarlılık bozulmasın).
     */
    List<AgentGateway.CharacterReference> characterReferences(VideoProject project, List<String> prompts) {
        if (project.getSeriesId() == null) return List.of();
        var seen = new TreeSet<String>();
        prompts.forEach(p -> seen.addAll(Dialogue.promptTags(p)));
        if (seen.isEmpty()) return List.of();
        var refs = new java.util.ArrayList<AgentGateway.CharacterReference>();
        var missing = new java.util.ArrayList<String>();
        for (var c : characters.findBySeriesIdOrderByOrderIndexAscIdAsc(project.getSeriesId())) {
            if (!seen.contains(c.getTag())) continue;
            if (c.getImageFile() == null) missing.add(c.getName() + " [" + c.getTag() + "]");
            else refs.add(new AgentGateway.CharacterReference(c.getTag(), c.getName(), c.getImageFile()));
        }
        if (!missing.isEmpty())
            throw new PipelineInputException("Sahnede geçen karakterin onaylı görseli yok: " + String.join(", ", missing)
                    + ". Diziler sayfasından görselini üretip onayla.");
        return refs;
    }

    /**
     * Dizi bölümünde konuşan karakterlerin onaylı sesleri (etiket → WAV yolu); dizi dışında ya da replik yoksa boş.
     * Konuşan bir karakterin onaylı sesi yoksa seslendirme hiç başlamaz (yarım bölüm çıkmasın).
     */
    Map<String, String> characterVoices(VideoProject project, List<ScriptPart> batch) {
        if (project.getSeriesId() == null) return Map.of();
        var spoken = new TreeSet<String>();
        batch.forEach(part -> spoken.addAll(Dialogue.tags(part.getText())));
        if (spoken.isEmpty()) return Map.of();
        var voices = new TreeMap<String, String>();
        var names = new TreeMap<String, String>();
        for (var c : characters.findBySeriesIdOrderByOrderIndexAscIdAsc(project.getSeriesId())) {
            names.put(c.getTag(), c.getName());
            if (spoken.contains(c.getTag()) && c.getVoiceFile() != null) voices.put(c.getTag(), c.getVoiceFile());
        }
        var missing = spoken.stream().filter(tag -> !voices.containsKey(tag))
                .map(tag -> names.getOrDefault(tag, tag) + " [" + tag + "]").toList();
        if (!missing.isEmpty())
            throw new PipelineInputException("Konuşan karakterin onaylı sesi yok: " + String.join(", ", missing)
                    + ". Diziler sayfasından sesini üretip onayla.");
        return voices;
    }

    Result generate(VideoProject project, StepType type) {
        if (type == StepType.VOICE) return generateVoices(project, PipelineStepHandler.RunOptions.DEFAULT);
        var batch = parts.findCurrentParts(project.getId());
        if (batch.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        return generateImages(project, batch);
    }

    /** VOICE: önce gerilim anları planlanır (bölümlerde yoksa), sonra her bölüm o anlarda duraklamalı seslendirilir. */
    Result generateVoices(VideoProject project, PipelineStepHandler.RunOptions options) {
        var batch = parts.findCurrentParts(project.getId());
        if (batch.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        String directory = paths.directory(project, OutputPaths.AUDIO);
        batch.forEach(part -> ScriptPartService.validateText(part.getText()));
        Map<String, String> voices;
        try {
            voices = characterVoices(project, batch);
        } catch (PipelineInputException ex) {
            return Result.failed(ex.getMessage());
        }
        String cueNote = planCues(project, batch, options);
        int ready = 0;
        for (var part : batch) {
            try {
                // Anlar yeni planlandıysa (zamanı yok) eski ses kullanılmaz: duraklamalı yeniden üretilir
                writeAudio(part, project, directory, PartCues.timed(part) ? part.getAudioFile() : null, voices);
                ready++;
            } catch (AgentException ex) {
                return Result.failed("Part " + part.getOrderIndex() + ": " + ex.getMessage()
                        + " Hazır part: " + ready + ".");
            }
        }
        String cast = voices.isEmpty() ? "" : "\nKarakter sesleri: " + String.join(", ", voices.keySet());
        return Result.done(ready + " bölümün sesi hazır.\nSes motoru: "
                + project.getChannel().effectiveVoiceEngine().label() + cast + cueNote);
    }

    // Gerilim anları isteğe bağlı: planlanamazsa seslendirme anlarsız sürer, adım düşmez
    private String planCues(VideoProject project, java.util.List<ScriptPart> batch,
                            PipelineStepHandler.RunOptions options) {
        if (batch.stream().allMatch(PartCues::planned)) return describeCues(batch, null);
        AgentGateway.CuePlan plan;
        try {
            plan = agent.planCues(project.getTopic(), batch.stream().map(ScriptPart::getText).toList(),
                    project.getFormat() == null ? "LONG" : project.getFormat().name(), paths.cueLibraryDir(),
                    AgentGateway.ChannelProfile.from(project.getChannel()), options.allowPaidApi());
        } catch (AgentException ex) {
            batch.forEach(part -> { PartCues.set(part, java.util.List.of()); parts.save(part); });
            return "\nGerilim anı: planlanamadı, anlarsız seslendirildi (" + ex.getMessage() + ")";
        }
        for (int i = 0; i < batch.size(); i++) {
            var spots = plan == null || plan.cues() == null || i >= plan.cues().size() ? null : plan.cues().get(i);
            PartCues.plan(batch.get(i), spots, plan == null ? 0 : plan.pauseSeconds());
            parts.save(batch.get(i));
        }
        return describeCues(batch, plan == null ? null : plan.llm());
    }

    private static String describeCues(java.util.List<ScriptPart> batch, AgentGateway.Llm llm) {
        var sounds = batch.stream().flatMap(p -> PartCues.of(p).stream())
                .map(c -> c.sound()).toList();
        if (sounds.isEmpty()) return "\nGerilim anı: yok (kütüphane boş ya da uygun an seçilmedi)";
        return "\nGerilim anı: " + sounds.size() + " (" + String.join(", ", sounds) + ")" + LlmUsageText.line(llm);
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
        // Dizi bölümü: sahnelerde geçen karakterlerin onaylı görselleri önceden denetlenir
        try {
            characterReferences(project, byPart.values().stream().flatMap(java.util.List::stream)
                    .filter(i -> !i.isUpload() && !i.isStock()).map(PartImage::getPrompt).toList());
        } catch (PipelineInputException ex) {
            return Result.failed(ex.getMessage());
        }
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
        String clips = project.getSeriesId() == null ? "" : sceneClips(project, batch, byPart);
        return Result.done(ready + " görsel hazır (" + batch.size() + " bölüm)." + clips);
    }

    /**
     * Dizi bölümü: konuşma sahneleri karakter kartlarıyla (Veo Fast, 8 sn), seçilen ortam sahneleri görselden
     * (Veo Lite) sessiz klip olur. Klibi olan atlanır. Reddedilen klip adımı bozmaz: sahne görselle kalır.
     */
    private String sceneClips(VideoProject project, java.util.List<ScriptPart> batch,
                              Map<Long, java.util.List<PartImage>> byPart) {
        int made = 0, kept = 0;
        double cost = 0;
        var failed = new java.util.ArrayList<String>();
        for (var part : batch) {
            for (var image : byPart.get(part.getId())) {
                if (image.getMotion() == null || image.getFile() == null) continue;
                if (image.getVideoFile() != null) {
                    kept++;
                    continue;
                }
                try {
                    var clip = makeClip(image, part, project, AMBIENT_MODEL);
                    made++;
                    cost += clip.estimatedCost();
                } catch (AgentException | PipelineInputException ex) {
                    failed.add("bölüm " + part.getOrderIndex() + " sahne " + image.getOrderIndex() + ": " + ex.getMessage());
                }
            }
        }
        if (made + kept + failed.size() == 0) return "";
        var text = new StringBuilder(String.format(java.util.Locale.ROOT,
                "\nSahne klipleri: %d yeni (~$%.2f, Google Cloud), %d hazırdı.", made, cost, kept));
        if (!failed.isEmpty())
            text.append("\nKlibi olmayan sahne (görselle devam eder): ").append(failed.size()).append("\n- ")
                    .append(String.join("\n- ", failed));
        return text.toString();
    }

    // Ortam klibi modeli (en ucuzu); karakterli sahne Python'da sabit Fast + 8 sn
    static final String AMBIENT_MODEL = "LITE";

    private AgentGateway.SceneVideo makeClip(PartImage image, ScriptPart part, VideoProject project, String model) {
        var dir = Path.of(paths.directory(project, OutputPaths.IMAGES));
        // Her üretimde yeni ad: tarayıcı/kurgu önbelleği eski klibi göstermesin
        var output = dir.resolve(String.format(java.util.Locale.ROOT, "part-%02d-%02d-veo-%d.mp4",
                part.getOrderIndex(), image.getOrderIndex(), System.currentTimeMillis()));
        String prompt = image.getPrompt() == null ? "" : image.getPrompt();
        var tags = Dialogue.promptTags(prompt);
        var cast = characters.findBySeriesIdOrderByOrderIndexAscIdAsc(project.getSeriesId());
        // Karakterli sahne: kartlar referans (Veo gerçekçi yüzü görselden canlandırmıyor)
        var refs = tags.isEmpty() ? List.<AgentGateway.CharacterReference>of() : characterReferences(project, List.of(prompt));
        // Konuşan: sahne planından (tek kişi). Eski planlarda yoksa komuttaki karakterler
        var speakers = image.getBeatText() == null ? List.<String>of()
                : image.getSpeaker() != null && tags.contains(image.getSpeaker()) ? List.of(image.getSpeaker())
                : cast.stream().map(SeriesCharacter::getTag).filter(tags::contains).toList();
        var result = agent.sceneVideo(image.getFile(), prompt, output.toString().replace('\\', '/'), model,
                project.getFormat().name(), sceneSeconds(image.getBeatText()),
                cast.stream().map(c -> new AgentGateway.SeriesCharacterInfo(c.getTag(), c.getName(), c.getPersonality()))
                        .toList(), refs, speakers);
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        image.setVideoFile(result.file());
        image.setVideoModel(result.model());
        images.save(image);
        return result;
    }

    /** Tek bölümün sesini yeniden üretir. */
    public ScriptPart regenerateAudio(Long partId) {
        return single(partId, StepType.VOICE, () -> {
            var part = parts.findWithProjectById(partId).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
            ScriptPartService.validateText(part.getText());
            var project = part.getProject(); // findWithProjectById ile yüklü
            return writeAudio(part, project, paths.directory(project, OutputPaths.AUDIO), null,
                    characterVoices(project, List.of(part)));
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

    // Konuşma hızı (kelime/sn): sahne metninden klip süresi tahmini
    private static final double WORDS_PER_SECOND = 2.5;

    /**
     * Sahne görselini Veo ile sessiz klibe çevirir (ücretli: sadece kullanıcı tıklayınca, model seçimi onun).
     * Şimdilik dizi bölümlerinde: sahne süresi kısa (replik/cümle), belgeselde 20+ sn'lik görsele klip yetmez.
     */
    public PartImage generateSceneVideo(Long imageId, String model) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        var run = state.startPart(partId, StepType.IMAGES);
        try {
            var image = images.findWithPartById(imageId).orElseThrow();
            var part = image.getPart();
            var project = part.getProject();
            if (project.getSeriesId() == null)
                throw new PipelineInputException("Klip şimdilik sadece dizi bölümlerinde kullanılabilir.");
            if (image.getFile() == null || safe(image.getFile()).isEmpty())
                throw new PipelineInputException("Önce sahnenin görselini üret; klip görselden yapılır.");
            makeClip(image, part, project, model);
            state.releasePart(run, true);
            return image;
        } catch (RuntimeException | Error failure) {
            // Klip olmadı ama hiçbir dosya değişmedi: Görseller adımı eski durumunda kalır
            try {
                state.restorePart(run);
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    /** Klibi kaldırır: kurguda yine durağan görsel kullanılır (dosya diskte kalır). */
    public PartImage removeSceneVideo(Long imageId) {
        var partId = images.partId(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        return single(partId, StepType.IMAGES, () -> {
            var image = images.findWithPartById(imageId).orElseThrow();
            image.setVideoFile(null);
            image.setVideoModel(null);
            return images.save(image);
        });
    }

    static Double sceneSeconds(String beatText) {
        if (beatText == null || beatText.isBlank()) return null;
        return beatText.trim().split("\\s+").length / WORDS_PER_SECOND;
    }

    public Optional<Path> videoFile(Long imageId) {
        var image = images.findById(imageId).orElseThrow(() -> new PipelineInputException("Görsel bulunamadı."));
        return safe(image.getVideoFile());
    }

    public AgentGateway.VeoModels veoModels() {
        return agent.veoModels();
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
    private ScriptPart writeAudio(ScriptPart part, VideoProject project, String directory, String cachedFile,
                                  Map<String, String> voices) {
        var cues = PartCues.of(part);
        String engine = project.getChannel().effectiveVoiceEngine().name();
        if (!voices.isEmpty() && !Dialogue.tags(part.getText()).isEmpty()) {
            // Dizi bölümü, çok sesli: anlatım kanal sesiyle, her replik kendi karakterinin onaylı sesiyle
            var result = agent.speakAs(part.getText(), paths.voiceFile(project.getChannel()), engine, voices,
                    directory, part.getOrderIndex(), cachedFile, cues.stream().map(PartCues.Cue::sentence).toList(),
                    cues.isEmpty() ? 0 : cues.getFirst().pause());
            if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
            if (result.file().equals(cachedFile)) return part;
            part.setAudioFile(result.file());
            if (!cues.isEmpty()) PartCues.timeAll(part, result.cueTimes());
            return parts.save(part);
        }
        if (cues.isEmpty()) {
            var result = agent.generateTts(part.getText(), paths.voiceFile(project.getChannel()), engine,
                    directory, part.getOrderIndex(), cachedFile);
            if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
            if (result.file().equals(cachedFile)) return part;
            part.setAudioFile(result.file());
            return parts.save(part);
        }
        // Gerilim anlarında duraklamalı seslendirme; anların zamanı kurguya saklanır
        var result = agent.speakWithPauses(part.getText(), paths.voiceFile(project.getChannel()), engine, directory,
                part.getOrderIndex(), cachedFile, cues.stream().map(PartCues.Cue::sentence).toList(),
                cues.getFirst().pause());
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        if (result.file().equals(cachedFile)) return part;
        part.setAudioFile(result.file());
        PartCues.timeAll(part, result.cueTimes());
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
        var refs = characterReferences(project, List.of(image.getPrompt()));
        var profile = AgentGateway.ChannelProfile.from(project.getChannel());
        // Karakterli sahne: onaylı kart(lar) referans (Seedream); diğerleri eski yoldan (Flux)
        var result = refs.isEmpty()
                ? agent.generateImage(image.getPrompt(), directory, part.getOrderIndex(), cachedFile,
                        project.getFormat().name(), image.getOrderIndex(), profile)
                : agent.generateSceneImage(image.getPrompt(), directory, part.getOrderIndex(), cachedFile,
                        project.getFormat().name(), image.getOrderIndex(), profile, refs);
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        if (result.file().equals(cachedFile)) return image;
        image.setFile(result.file());
        return images.save(image);
    }
}
