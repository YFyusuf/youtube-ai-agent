package com.curiosity.agent_backend.config;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.repository.PartImageRepository;
import com.curiosity.agent_backend.service.PipelineState;
import com.curiosity.agent_backend.service.ScriptPartService;
import com.curiosity.agent_backend.service.VideoProjectService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

// Eski tek görselli part'lar açılışta bölüm görseline (1. sıra) taşınır; kullanıcının DB'sinde çalışır
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class PartImageMigrationTest {
    @Autowired StudioDataInitializer initializer;
    @Autowired VideoProjectService projects;
    @Autowired PipelineState state;
    @Autowired ScriptPartService parts;
    @Autowired PartImageRepository images;
    @Autowired JdbcTemplate jdbc;

    @Test void legacySingleImageColumnsMoveToFirstSectionImageOnce() {
        // Eski şemadaki kolonlar (yeni kurulumda yoklar)
        jdbc.execute("ALTER TABLE script_part ADD COLUMN IF NOT EXISTS image_prompt TEXT");
        jdbc.execute("ALTER TABLE script_part ADD COLUMN IF NOT EXISTS image_file VARCHAR(255)");
        jdbc.execute("ALTER TABLE script_part ADD COLUMN IF NOT EXISTS manual_image_prompt BOOLEAN");
        var project = projects.createProject("Legacy", "legacy-" + UUID.randomUUID(), null, null);
        var scriptStep = project.getSteps().stream().filter(s -> s.getType() == StepType.SCRIPT).findFirst().orElseThrow();
        state.saveScript(scriptStep.getId(), "Old.");
        parts.replaceParts(project, List.of("Old."));
        var part = parts.getParts(project.getId()).getFirst();
        jdbc.update("UPDATE script_part SET image_prompt = 'old scene', image_file = 'C:/x/part-01.jpg', "
                + "manual_image_prompt = true WHERE id = ?", part.getId());

        initializer.initialize();
        initializer.initialize(); // ikinci açılış: tekrar taşımaz

        var moved = images.findForParts(List.of(part.getId()));
        assertEquals(1, moved.size());
        assertEquals(1, moved.getFirst().getOrderIndex());
        assertEquals("old scene", moved.getFirst().getPrompt());
        assertEquals("C:/x/part-01.jpg", moved.getFirst().getFile());
        assertTrue(moved.getFirst().getManualPrompt());
        assertNull(jdbc.queryForObject("SELECT image_prompt FROM script_part WHERE id = ?", String.class, part.getId()));
    }
}
