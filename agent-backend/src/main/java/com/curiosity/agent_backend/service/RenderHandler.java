package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.PartImage;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** RENDER adımı: part ses + görsellerini sırayla final videoya kurgular (iş Python'da, ffmpeg). */
@Component
class RenderHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;
    private final OutputPaths paths;
    private final MusicService music;

    RenderHandler(AgentGateway agent, ScriptPartService parts, OutputPaths paths, MusicService music) {
        this.agent = agent;
        this.parts = parts;
        this.paths = paths;
        this.music = music;
    }

    @Override
    public StepType supportedType() {
        return StepType.RENDER;
    }

    /** Dizi bölümünün sonundaki kart (siyah zemin, beyaz yazı, darbe sesi). */
    static final String END_CARD = "TO BE CONTINUED...";

    /** Hızlı kesim sadece FAST kanalın dizi dışı Short'unda (dizi bölümü sahne kurgusu, diğerleri belgesel). */
    static boolean isFastEdit(VideoProject project) {
        return project.getFormat() == VideoFormat.SHORT && project.getSeriesId() == null
                && project.getChannel() != null && project.getChannel().isFastEdit();
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var current = parts.getParts(project.getId());
        if (current.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        var renderParts = new ArrayList<AgentGateway.RenderPart>();
        var imagesByPart = parts.imagesByPart(current);
        boolean fast = isFastEdit(project);
        // Dizi bölümü: görsel sahnesinin ilk kelimesinde (konuşan ekranda); sahne metinleri kurguya gider
        boolean scenes = !fast && project.getSeriesId() != null;
        for (ScriptPart part : current) {
            if (part.getAudioFile() == null)
                return Result.failed("Part " + part.getOrderIndex() + " için ses yok. Önce seslendirmeyi tamamla.");
            var images = imagesByPart.get(part.getId());
            if (images.isEmpty() || images.stream().anyMatch(i -> i.getFile() == null))
                return Result.failed("Part " + part.getOrderIndex() + " için görsel eksik. Önce görselleri tamamla.");
            renderParts.add(new AgentGateway.RenderPart(part.getAudioFile(),
                    images.stream().map(PartImage::getFile).toList(), part.getText(), beatTexts(images, fast || scenes),
                    PartCues.forRender(part), videos(images)));
        }
        // Fon müziği kullanıcı onayı olmadan eklenmez: seçilene kadar adım bekler (tam otomatikte bile)
        if (project.getMusicChoice() == null)
            return Result.waiting("Müzik seçimi bekleniyor: bu adımın altındaki Müzik kartından bir parça seç "
                    + "ya da müziksiz devam et. Seçince kurgu kaldığı yerden başlar.");
        var format = project.getFormat();
        var result = agent.render(new AgentGateway.RenderJob(
                renderParts, paths.finalVideo(project), paths.renderDir(project),
                format.width(), format.height(),
                paths.brandDir(project.getChannel()), null, project.getId(), format.name(),
                fast ? "FAST" : scenes ? "SCENES" : "DOCUMENTARY", paths.sfxDir(), music.renderFile(project), paths.cueLibraryDir(),
                project.getSeriesId() != null ? END_CARD : null, paths.fontsDir()));
        return Result.done(describe(result, scenes));
    }

    // Veo klipleri görsellerle aynı sırada; hiç klip yoksa null (kurgu eskisi gibi)
    private static List<String> videos(List<PartImage> images) {
        if (images.stream().allMatch(i -> i.getVideoFile() == null)) return null;
        return images.stream().map(PartImage::getVideoFile).toList();
    }

    // Vuruş metinleri görsellerle aynı sırada; biri bile eksikse (eski plan) null -> agent eşit böler
    private static List<String> beatTexts(List<PartImage> images, boolean timed) {
        if (!timed ||images.stream().anyMatch(i -> i.getBeatText() == null || i.getBeatText().isBlank())) return null;
        return images.stream().map(PartImage::getBeatText).toList();
    }

    private static String beatTimingText(String timing) {
        if ("whisper".equals(timing)) return "her görsel kendi vuruşunun ilk kelimesinde (Whisper)";
        if ("kısmen whisper".equals(timing)) return "vuruş başında (bazı bölümler tahmini)";
        if ("tahmini".equals(timing)) return "vuruş başında, tahmini (Whisper yok)";
        return "eşit aralıklı (vuruş metinleri bölüm metnine uymuyor; görsel planını yeniden çalıştır)";
    }

    // Whisper yoksa altyazı tahmini zamanlanır; kullanıcı nasıl düzelteceğini görsün
    private static String timingText(String timing) {
        if ("whisper".equals(timing)) return "Whisper (kelime kelime sese oturur)";
        if ("kısmen whisper".equals(timing)) return "kısmen Whisper (bazı bölümler tahmini)";
        return "tahmini (tam isabet için faster-whisper kur)";
    }

    // İşlemciye düştüyse kullanıcı görsün (çalışır ama ekran kartından yavaş)
    private static String deviceText(String device) {
        if ("cuda".equals(device)) return " [ekran kartı]";
        if ("cpu".equals(device)) return " [işlemci — ekran kartı kullanılamadı, agent terminaline bak]";
        return "";
    }

    private static String describe(AgentGateway.Rendered r, boolean scenes) {
        long seconds = Math.round(r.durationSeconds());
        String length = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
        return "Video hazır: " + length + ", " + r.scenes() + " sahne ("
                + (r.scenes() - r.renderedScenes()) + " sahne önbellekten).\n"
                + (r.captions() > 0
                    ? "Altyazı: " + r.captions() + " satır, zamanlama: " + timingText(r.captionTiming()) + deviceText(r.captionDevice())
                            + "; açılış/outro yok (Short)\n"
                    : "Outro: " + (r.outro() ? "eklendi" : "yok (assets/brand altında outro.png + outro-voice-*.wav yok)") + "\n")
                + (r.beatTiming() != null ? (scenes ? "Sahne zamanlaması: " : "Hızlı kesim: ")
                        + beatTimingText(r.beatTiming()) + "\n" : "")
                + (r.sfx() > 0 ? "Ses efekti: " + r.sfx() + " (geçişlerde whoosh, açılışta vuruş; assets/sfx)\n" : "")
                + (r.cues() > 0 ? "Gerilim anı: " + r.cues() + " (duraklamada ses; assets/library/sfx)\n" : "")
                + (r.videoClips() > 0 ? "Hareketli sahne: " + r.videoClips() + " (Veo klibi)\n" : "")
                + (r.endCard() != null ? "Kapanış kartı: " + r.endCard() + " ("
                        + (r.endCardSound() != null ? r.endCardSound() : "sessiz; assets/library/sfx boş") + ")\n" : "")
                + "Fon müziği: " + (r.music() != null ? r.music() : "yok (müziksiz seçildi)") + "\n"
                + "Kodlayıcı: " + ("h264_nvenc".equals(r.encoder()) ? "ekran kartı (NVENC)" : "işlemci (libx264)") + "\n"
                + "Dosya: " + r.file();
    }
}
