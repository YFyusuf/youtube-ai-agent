package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.PartImage;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Locale;

/** RENDER adımı: part ses + görsellerini sırayla final videoya kurgular (iş Python'da, ffmpeg). */
@Component
class RenderHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;
    private final OutputPaths paths;

    RenderHandler(AgentGateway agent, ScriptPartService parts, OutputPaths paths) {
        this.agent = agent;
        this.parts = parts;
        this.paths = paths;
    }

    @Override
    public StepType supportedType() {
        return StepType.RENDER;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var current = parts.getParts(project.getId());
        if (current.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        var renderParts = new ArrayList<AgentGateway.RenderPart>();
        var imagesByPart = parts.imagesByPart(current);
        for (ScriptPart part : current) {
            if (part.getAudioFile() == null)
                return Result.failed("Part " + part.getOrderIndex() + " için ses yok. Önce seslendirmeyi tamamla.");
            var images = imagesByPart.get(part.getId());
            if (images.isEmpty() || images.stream().anyMatch(i -> i.getFile() == null))
                return Result.failed("Part " + part.getOrderIndex() + " için görsel eksik. Önce görselleri tamamla.");
            renderParts.add(new AgentGateway.RenderPart(part.getAudioFile(),
                    images.stream().map(PartImage::getFile).toList(), part.getText()));
        }
        var format = project.getFormat();
        var result = agent.render(new AgentGateway.RenderJob(
                renderParts, paths.finalVideo(project), paths.renderDir(project),
                format.width(), format.height(),
                paths.brandDir(project.getChannel()), paths.musicDir(), project.getId(), format.name()));
        return Result.done(describe(result));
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

    private static String describe(AgentGateway.Rendered r) {
        long seconds = Math.round(r.durationSeconds());
        String length = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
        return "Video hazır: " + length + ", " + r.scenes() + " sahne ("
                + (r.scenes() - r.renderedScenes()) + " sahne önbellekten).\n"
                + (r.captions() > 0
                    ? "Altyazı: " + r.captions() + " satır, zamanlama: " + timingText(r.captionTiming()) + deviceText(r.captionDevice())
                            + "; açılış/outro yok (Short)\n"
                    : "Outro: " + (r.outro() ? "eklendi" : "yok (assets/brand altında outro.png + outro-voice-*.wav yok)") + "\n")
                + "Fon müziği: " + (r.music() != null ? r.music() : "yok (assets/music klasörü boş)") + "\n"
                + "Kodlayıcı: " + ("h264_nvenc".equals(r.encoder()) ? "ekran kartı (NVENC)" : "işlemci (libx264)") + "\n"
                + "Dosya: " + r.file();
    }
}
