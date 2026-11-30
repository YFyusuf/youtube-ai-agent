package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-legacy-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class LegacyArchiveIntegrationTest {
    @Autowired LegacyArchiveService legacy;
    @Autowired VideoProjectService projects;
    @Autowired VideoProjectRepository repository;
    @Autowired OutputPaths paths;

    @Test void listsOnlyPreSystemVideosWithTitlesAndServesTheirFilesSafely() throws Exception {
        var root = Path.of(paths.archiveRoot());
        var tag = UUID.randomUUID().toString().substring(0, 8);
        var withMeta = Files.createDirectories(root.resolve("curiosity-of-things/long/2026-06-25_backrooms-" + tag + "/final"));
        Files.writeString(withMeta.resolve("metadata.json"), "{\"title\": \"The Backrooms Explained\"}");
        Files.writeString(withMeta.resolve("video.mp4"), "v");
        Files.writeString(withMeta.resolve("thumbnail.png"), "t");
        var noMeta = Files.createDirectories(root.resolve("curiosity-of-things/shorts/2026-07-08_time-travel-" + tag + "/final"));
        Files.writeString(noMeta.resolve("video.mp4"), "v");
        Files.createDirectories(root.resolve("curiosity-of-things/long/not-a-project-folder"));
        // Sistemin kendi arşivlediği proje eski arşiv sayılmaz
        var project = projects.createProject("Owned", "owned-" + tag, null, null);
        var ownedDir = Files.createDirectories(root.resolve("curiosity-of-things/long/2026-11-28_owned-" + tag + "/final"));
        project.setArchiveDir(ownedDir.getParent().toString().replace('\\', '/'));
        repository.save(project);

        var list = legacy.list().stream().filter(v -> v.id().endsWith(tag)).toList();
        assertEquals(2, list.size(), list.toString());
        var backrooms = list.stream().filter(v -> v.id().contains("backrooms")).findFirst().orElseThrow();
        assertEquals("The Backrooms Explained", backrooms.title());
        assertEquals("long", backrooms.format());
        assertTrue(backrooms.hasVideo() && backrooms.hasThumbnail());
        var timeTravel = list.stream().filter(v -> v.id().contains("time-travel")).findFirst().orElseThrow();
        assertTrue(timeTravel.title().startsWith("Time travel"), timeTravel.title());
        assertEquals("shorts", timeTravel.format());
        assertFalse(timeTravel.hasThumbnail());

        assertTrue(legacy.file(backrooms.id(), "video").isPresent());
        assertTrue(legacy.file(backrooms.id(), "thumbnail").isPresent());
        assertTrue(legacy.file(backrooms.id(), "script").isEmpty());
        // Yol kaçışı: arşiv dışına çıkılamaz
        assertTrue(legacy.file("../../../Windows", "video").isEmpty());
        assertTrue(legacy.file(backrooms.id() + "/../../../..", "video").isEmpty());
    }
}
