package com.curiosity.agent_backend.config;

import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.PipelineMode;
import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.RunState;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.ChannelRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import com.curiosity.agent_backend.service.PipelineState;
import com.curiosity.agent_backend.service.Slugs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Açılışta varsayılan kanalı oluşturur ve eski proje kayıtlarını yeni klasör
 * yapısına uyarlar (kanal/format boşsa doldurur, Türkçe karakterli slug'ı düzeltir)
 * ve eski 12 adımlık pipeline kayıtlarını yeni 10 adıma çevirir.
 * Migration aracı olmadığı için (ddl-auto=update) bu iş burada yapılıyor.
 */
@Component
class StudioDataInitializer {
    private static final Logger log = LoggerFactory.getLogger(StudioDataInitializer.class);

    private final ChannelRepository channels;
    private final VideoProjectRepository projects;
    private final String defaultChannel;
    private final JdbcTemplate jdbc;

    StudioDataInitializer(ChannelRepository channels, VideoProjectRepository projects,
                          @Value("${content.default-channel}") String defaultChannel, JdbcTemplate jdbc) {
        this.channels = channels;
        this.projects = projects;
        this.defaultChannel = defaultChannel;
        this.jdbc = jdbc;
    }

    // Eski adım adı -> yeni adım adı (null: adım kaldırıldı)
    private static final String[][] RENAMED_STEPS = {
            {"SCRIPT_GENERATE", "SCRIPT"}, {"SCRIPT_SPLIT", "SPLIT"}, {"IMAGE_PROMPT", "VISUAL_PROMPTS"},
            {"TTS_GENERATE", "VOICE"}, {"IMAGE_GENERATE", "IMAGES"}, {"EDIT", "RENDER"}, {"UPLOAD", "PUBLISH"}};
    private static final String REMOVED_STEPS = "'SCRIPT_REVIEW', 'TTS_QC', 'IMAGE_QC'";

    /**
     * Eski adım adlarını SQL ile çevirir. Entity yüklenmeden önce çalışmalı:
     * Hibernate tanımadığı enum değeriyle satır okuyamaz. Hibernate'in enum
     * kolonlarına koyduğu CHECK kısıtı ddl-auto=update ile güncellenmediği için
     * kaldırılır; yoksa yeni adım/durum değerleri yazılamaz.
     */
    private void migrateStepRows() {
        jdbc.execute("ALTER TABLE IF EXISTS pipeline_step DROP CONSTRAINT IF EXISTS pipeline_step_type_check");
        jdbc.execute("ALTER TABLE IF EXISTS pipeline_step DROP CONSTRAINT IF EXISTS pipeline_step_status_check");
        int changed = 0;
        for (var pair : RENAMED_STEPS)
            changed += jdbc.update("UPDATE pipeline_step SET type = ? WHERE type = ?", pair[1], pair[0]);
        changed += jdbc.update("DELETE FROM pipeline_step WHERE type IN (" + REMOVED_STEPS + ")");
        if (changed > 0) log.info("Eski pipeline adımları yeni listeye çevrildi ({} satır)", changed);
    }

    /**
     * Eski düzende her part'ın tek görseli script_part'ın kendi kolonlarındaydı
     * (image_prompt, image_file). Bunları part_image tablosuna 1. görsel olarak taşır,
     * sonra eski kolonları boşaltır (tekrar çalışırsa iş yapmaz). Yeni kurulumda
     * bu kolonlar hiç yoktur.
     */
    private void migratePartImages() {
        Integer legacy = jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_name = 'script_part' AND column_name IN ('image_prompt', 'image_file', 'manual_image_prompt')
                """, Integer.class);
        if (legacy == null || legacy < 3) return;
        int moved = jdbc.update("""
                INSERT INTO part_image (part_id, order_index, prompt, manual_prompt, file)
                SELECT sp.id, 1, sp.image_prompt, sp.manual_image_prompt, sp.image_file FROM script_part sp
                WHERE (sp.image_prompt IS NOT NULL OR sp.image_file IS NOT NULL)
                  AND NOT EXISTS (SELECT 1 FROM part_image pi WHERE pi.part_id = sp.id)
                """);
        jdbc.update("""
                UPDATE script_part SET image_prompt = NULL, image_file = NULL, manual_image_prompt = NULL
                WHERE image_prompt IS NOT NULL OR image_file IS NOT NULL OR manual_image_prompt IS NOT NULL
                """);
        if (moved > 0) log.info("Eski part görselleri bölüm görsellerine taşındı ({} satır)", moved);
    }

    /**
     * Uygulama bir adımın ortasında kapandıysa adım RUNNING, motor ACTIVE kalır
     * ve proje sonsuza kadar kilitli görünür. Açılışta bunları serbest bırakır.
     */
    private static boolean recoverInterrupted(VideoProject project) {
        boolean changed = false;
        for (var step : project.getSteps()) {
            if (step.getStatus() == StepStatus.RUNNING) {
                step.setStatus(StepStatus.FAILED);
                step.setLog("Uygulama yeniden başladı; adım yarıda kaldı. Tekrar çalıştırabilirsin.");
                changed = true;
            }
        }
        if (project.getRunState() == null || project.getRunState() == RunState.ACTIVE) {
            project.setRunState(RunState.IDLE);
            changed = true;
        }
        if (project.getMode() == null) { project.setMode(PipelineMode.HYBRID); changed = true; }
        if (project.getStopRequested() == null || project.isStopRequested()) {
            project.setStopRequested(false);
            changed = true;
        }
        return changed;
    }

    // Her projede yeni listedeki tüm adımlar olsun, sıra numaraları güncel olsun
    private static boolean alignSteps(VideoProject project) {
        boolean changed = false;
        for (var type : StepType.values()) {
            if (project.getSteps().stream().noneMatch(s -> s.getType() == type)) {
                var step = new PipelineStep();
                step.setType(type);
                project.addStep(step);
                changed = true;
            }
        }
        for (var step : project.getSteps()) {
            if (step.getOrderIndex() != step.getType().ordinal()) {
                step.setOrderIndex(step.getType().ordinal());
                changed = true;
            }
        }
        return changed;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initialize() {
        migrateStepRows();
        migratePartImages();
        // ddl-auto=update kolon tipini değiştirmez: eski varchar(255) konu kolonu TEXT'e çevrilir (tekrar çalışması zararsız)
        jdbc.execute("ALTER TABLE IF EXISTS video_project ALTER COLUMN topic TYPE TEXT");
        Channel channel = channels.findBySlug(defaultChannel).orElseGet(() -> {
            var created = new Channel();
            created.setSlug(defaultChannel);
            created.setName("Curiosity of Things");
            created.setVoiceFile("curiosity-narrator.wav");
            log.info("Varsayılan kanal oluşturuldu: {}", defaultChannel);
            return channels.save(created);
        });

        for (var project : projects.findAll()) {
            boolean changed = alignSteps(project) | recoverInterrupted(project);
            if (project.getChannel() == null) { project.setChannel(channel); changed = true; }
            if (project.getFormat() == null) { project.setFormat(VideoFormat.LONG); changed = true; }
            if (!Slugs.isValid(project.getFolderName())) {
                String slug = Slugs.of(project.getFolderName() == null ? project.getTopic() : project.getFolderName());
                // Aynı slug başka projede varsa id ile ayrıştır
                if (projects.existsByFolderNameIgnoreCaseAndIdNot(slug, project.getId()))
                    slug = slug + "-" + project.getId();
                project.setFolderName(slug);
                changed = true;
            }
            if (changed) PipelineState.refresh(project);
            if (changed) log.info("Proje yeni yapıya uyarlandı id={} folder={}", project.getId(), project.getFolderName());
        }
    }
}
