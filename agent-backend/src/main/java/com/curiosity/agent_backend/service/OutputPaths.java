package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.ZoneId;

/**
 * Çalışma alanındaki yolların tek kaynağı:
 * {base}/projects/{kanal}/{long|shorts}/{yyyy-mm-dd}_{slug}/{kategori}
 * {base}/assets/voices/{ses dosyası}
 * Arşivlenen proje: {archive}/{kanal}/{long|shorts}/{yyyy-mm-dd}_{slug} (Drive)
 */
@Component
public class OutputPaths {
    public static final String AUDIO = "audio";
    public static final String IMAGES = "images";
    public static final String RENDER = "render";
    public static final String FINAL = "final";

    private final String base;
    private final String archive;
    private final VideoProjectRepository projects;

    public OutputPaths(@Value("${content.base-dir}") String base,
                       @Value("${content.archive-dir}") String archive,
                       VideoProjectRepository projects) {
        this.base = base.replace('\\', '/').replaceAll("/+$", "");
        this.archive = archive.replace('\\', '/').replaceAll("/+$", "");
        this.projects = projects;
    }

    /** Üretim için kategori klasörü; klasör adı geçersiz ya da çakışıyorsa üretimi durdurur. */
    String directory(VideoProject project, String category) {
        if (!Slugs.isValid(project.getFolderName()))
            throw new PipelineInputException("Geçerli bir proje klasörü belirleyin.");
        if (projects.existsByFolderNameIgnoreCaseAndIdNot(project.getFolderName(), project.getId()))
            throw new PipelineInputException("Klasör birden fazla projeye ait. Önce benzersiz bir ad belirleyin.");
        return projectDirectory(project) + "/" + category;
    }

    /** Tüm projelerin kökü (çalışma alanı/projects); silme bunun dışına çıkmaz. */
    public String projectsRoot() {
        return base + "/projects";
    }

    /** Projenin kök klasörü (arayüzde gösterim için de kullanılır). */
    public String projectDirectory(VideoProject project) {
        if (project.getChannel() == null || project.getFormat() == null || project.getCreatedAt() == null)
            throw new PipelineInputException("Projenin kanal/format bilgisi eksik.");
        String date = project.getCreatedAt().atZone(ZoneId.systemDefault()).toLocalDate().toString();
        return base + "/projects/" + project.getChannel().getSlug() + "/" + project.getFormat().folder()
                + "/" + date + "_" + project.getFolderName();
    }

    /**
     * Stok kökü: paylaşılmayı bekleyen paketler. Arşivin yanındaki "stok" klasörü
     * (G:/Drive'ım/CuriosityStudio/stok). Testler arşivi geçici klasöre çevirince stok da oraya gider.
     */
    public String stockRoot() {
        var parent = Path.of(archive).getParent();
        return (parent == null ? archive : parent.toString().replace('\\', '/')) + "/stok";
    }

    /** Projenin stok klasörü: {stok}/{kanal}/{long|shorts}/{tarih}_{slug} */
    public String stockDirectory(VideoProject project) {
        return stockRoot() + projectDirectory(project).substring((base + "/projects").length());
    }

    /** Arşiv kökü (Drive). */
    public String archiveRoot() {
        return archive;
    }

    /** Projenin arşivdeki klasörü (çalışma alanındakiyle aynı yapı, "projects/" olmadan). */
    public String archiveDirectory(VideoProject project) {
        return archive + projectDirectory(project).substring((base + "/projects").length());
    }

    /**
     * Dosya çalışma alanının ya da arşivin içinde mi? Arayüze dosya verirken yol
     * kaçışını engeller; arşivlenmiş projelerin önizlemeleri Drive'dan okunur.
     */
    public boolean isInsideWorkspace(Path file) {
        var normalized = file.toAbsolutePath().normalize();
        return normalized.startsWith(Path.of(base).toAbsolutePath().normalize())
                || normalized.startsWith(Path.of(archive).toAbsolutePath().normalize());
    }

    // Arşivlenmiş projenin yayın dosyaları Drive'da durur
    private String finalDir(VideoProject project) {
        return project.getArchiveDir() != null ? project.getArchiveDir() + "/" + FINAL : directory(project, FINAL);
    }

    String voiceFile(Channel channel) {
        return voicesDir() + "/" + channel.getVoiceFile();
    }

    /** Kanal referans sesleri (XTTS klonlama). */
    String voicesDir() {
        return base + "/assets/voices";
    }

    /** Çalışma alanı kökü (Ayarlar ekranında gösterim için). */
    public String baseDir() {
        return base;
    }

    /** Kurgunun önbelleği ve ara dosyaları (arşive gitmez). */
    String renderDir(VideoProject project) {
        return directory(project, RENDER);
    }

    /** Yayınlanacak video: final/video.mp4 */
    public String finalVideo(VideoProject project) {
        return finalDir(project) + "/video.mp4";
    }

    /** Yayın paketinin metadata dosyası: final/metadata.json */
    public String metadataFile(VideoProject project) {
        return finalDir(project) + "/metadata.json";
    }

    /** Kapak adayları: final/thumbnails/thumbnail-01.jpg ... */
    String thumbnailsDir(VideoProject project) {
        return directory(project, FINAL) + "/thumbnails";
    }

    /** Seçilen kapak: final/thumbnail.jpg */
    public String finalThumbnail(VideoProject project) {
        return finalDir(project) + "/thumbnail.jpg";
    }

    /** Kanal fontları (kapak yazısı için assets/fonts/thumbnail.ttf tercih edilir). */
    String fontsDir() {
        return base + "/assets/fonts";
    }

    /** Kanalın outro görseli ve kapanış sesleri. */
    String brandDir(Channel channel) {
        return base + "/assets/brand/" + channel.getSlug();
    }

    /** Fon müzikleri; boşsa video müziksiz üretilir. */
    String musicDir() {
        return base + "/assets/music";
    }

    /** Tek seferlik üretilmiş fon müziği kütüphanesi; kullanıcı proje başına buradan seçer. */
    public String musicLibraryDir() {
        return base + "/assets/library/music";
    }

    /** Tek seferlik üretilmiş gerilim sesleri ({tür}-NN.mp3); türler dosya adının ön ekinden. */
    public String cueLibraryDir() {
        return base + "/assets/library/sfx";
    }

    /** Hızlı kesim ses efektleri (whoosh*, hit*); boşsa agent ffmpeg ile üretip buraya yazar. */
    /** Dizi karakterinin kart dosyaları (görsel adayları, onaylı görsel, ileride ses). Etiket sabit olduğu için yol da sabit. */
    public String characterDir(Long seriesId, String tag) {
        if (seriesId == null || tag == null || !tag.matches("[A-Z0-9]+(_[A-Z0-9]+)*"))
            throw new PipelineInputException("Geçersiz karakter etiketi.");
        return base + "/assets/characters/series-" + seriesId + "/" + tag;
    }

    String sfxDir() {
        return base + "/assets/sfx";
    }
}
