package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * PUBLISH adımı (şimdilik elle yükleme): paketi kalite kontrolünden geçirir, yükleme
 * kontrol listesini yazar ve WAITING'de durur. Kullanıcı videoyu yükleyip linkini
 * girince PublicationService adımı bitirir. Böylece tam otomatik modda bile video
 * yüklenmeden ARCHIVE çalışmaz.
 */
@Component
class PublishHandler implements PipelineStepHandler {
    static final String CHECKLIST = "yukleme-kontrol-listesi.txt";

    private final AgentGateway agent;
    private final OutputPaths paths;

    PublishHandler(AgentGateway agent, OutputPaths paths) {
        this.agent = agent;
        this.paths = paths;
    }

    @Override
    public StepType supportedType() {
        return StepType.PUBLISH;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        if (project.getYoutubeUrl() != null)
            return Result.done("Zaten yayınlandı: " + project.getYoutubeUrl());
        if (project.getStockDir() != null)
            return Result.done("Stokta: " + project.getStockDir() + "\nYükleyince linki Yayın kartına gir.");
        var metadata = project.getMetadata();
        if (metadata == null || metadata.getTitle() == null)
            return Result.failed("Başlık/açıklama yok. Önce METADATA adımı çalışmalı.");

        var format = project.getFormat();
        var check = agent.inspectPackage(paths.finalVideo(project), paths.finalThumbnail(project),
                format.width(), format.height(), format.name());
        if (!check.ok())
            return Result.failed("Yükleme paketi kontrolden geçmedi:\n- " + String.join("\n- ", check.problems()));

        writeChecklist(project);
        return Result.waiting("Yükleme paketi hazır ve kontrolden geçti.\n"
                + "1. Yayın kartındaki bilgileri kopyalayıp videoyu YouTube Studio'ya yükle.\n"
                + "2. \"Değiştirilmiş veya yapay içerik\" sorusuna EVET de.\n"
                + "3. Yayın linkini karta yapıştırıp \"Yayınlandı olarak işaretle\"ye bas.\n"
                + "Şimdi paylaşmayacaksan \"Stoğa ekle\": paket Drive'daki stok klasörüne kopyalanır.\n"
                + "Kontrol listesi: final/" + CHECKLIST);
    }

    private void writeChecklist(VideoProject project) {
        var meta = project.getMetadata();
        boolean isShort = project.getFormat() == VideoFormat.SHORT;
        String text = """
                YÜKLEME KONTROL LİSTESİ — %s
                ==========================================

                Dosyalar (bu klasörde):
                  video.mp4      -> YouTube Studio > Oluştur > Video yükle
                  thumbnail.jpg  -> Ayrıntılar > Küçük resim
                %s
                BAŞLIK:
                %s

                AÇIKLAMA:
                %s

                ETİKETLER (Ayrıntılar > Daha fazla göster > Etiketler):
                %s

                AYARLAR:
                  [ ] Kitle: "Hayır, çocuklara özel değil"
                  [ ] Değiştirilmiş veya yapay içerik: EVET (klonlanmış ses + gerçekçi yapay görseller)
                  [ ] Video dili: İngilizce
                  [ ] Kategori: Eğitim (ya da Eğlence)
                  [ ] Görünürlük: Herkese açık ya da planla
                %s
                Yükledikten sonra linki arayüzdeki Yayın kartına gir.
                """.formatted(project.getTopic(),
                isShort ? "  (Short: dikey video, 3 dakikadan kısa; Instagram Reels'e de aynı dosyayı yükleyebilirsin)\n" : "",
                meta.getTitle(), meta.getDescription(), String.join(", ", meta.tagList()),
                isShort ? "  [ ] Instagram Reels: aynı video + başlık/açıklama\n" : "");
        var file = Path.of(paths.finalVideo(project)).resolveSibling(CHECKLIST);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
        } catch (IOException ex) {
            throw new UncheckedIOException("Kontrol listesi yazılamadı", ex);
        }
    }
}
