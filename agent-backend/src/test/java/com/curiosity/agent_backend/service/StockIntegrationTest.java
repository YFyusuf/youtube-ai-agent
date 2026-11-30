package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoMetadata;
import com.curiosity.agent_backend.domain.VideoProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

// Stok kökü arşivin yanındaki "stok" klasörü: burada %TEMP%/curiosity-drive-test/stok (Drive'a yazılmaz)
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-drive-test/archive"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class StockIntegrationTest {
    @Autowired VideoProjectService projects;
    @Autowired PipelineService pipeline;
    @Autowired StockService stock;
    @Autowired PublicationService publication;
    @Autowired MetadataService metadata;
    @Autowired ThumbnailService thumbnails;
    @Autowired OutputPaths paths;
    @Autowired com.curiosity.agent_backend.repository.PipelineStepRepository steps;
    @MockitoBean AgentGateway agent;

    private Long step(VideoProject project, StepType type) {
        return project.getSteps().stream().filter(s -> s.getType() == type).findFirst().orElseThrow().getId();
    }

    // Yayına hazır paket: video + kapak + metadata, PUBLISH kontrolden geçmiş (WAITING)
    private VideoProject readyPackage() throws Exception {
        var project = projects.createProject("Stock Test", "stock-" + UUID.randomUUID(), null, null);
        var all = steps.findByProjectIdOrderByOrderIndexAsc(project.getId());
        all.stream().filter(s -> List.of(StepType.RENDER, StepType.METADATA, StepType.THUMBNAIL).contains(s.getType()))
                .forEach(s -> s.setStatus(StepStatus.DONE));
        steps.saveAll(all);
        metadata.store(project.getId(), new VideoMetadata("The Vault", List.of("The Vault"), "What stayed?", List.of("dark", "history")));
        var fresh = projects.getProject(project.getId());
        var finalDir = Files.createDirectories(Path.of(paths.finalVideo(fresh)).getParent());
        Files.writeString(finalDir.resolve("video.mp4"), "video-bytes");
        var candidate = Files.createDirectories(finalDir.resolve("thumbnails")).resolve("thumbnail-01.jpg");
        Files.writeString(candidate, "thumb-bytes");
        thumbnails.store(project.getId(), List.of(candidate.toString()));
        thumbnails.select(project.getId(), 1);
        when(agent.inspectPackage(anyString(), anyString(), eq(1920), eq(1080), eq("LONG")))
                .thenReturn(new AgentGateway.PackageCheck(true, List.of()));
        assertEquals(StepStatus.WAITING, pipeline.runStep(step(project, StepType.PUBLISH)).getStatus());
        return project; // adım listesi yüklü olan nesne
    }

    @Test void stockCopiesTheUploadPackageAndPublishingLaterRemovesIt() throws Exception {
        Files.createDirectories(Path.of(paths.archiveRoot()).getParent()); // "Drive" açık
        var project = readyPackage();

        var stocked = stock.addToStock(project.getId());
        var dir = Path.of(stocked.getStockDir());
        assertTrue(dir.startsWith(Path.of(paths.stockRoot()).toAbsolutePath().normalize()), dir.toString());
        assertTrue(dir.toString().replace('\\', '/').contains("/stok/curiosity-of-things/long/"), dir.toString());
        assertEquals("video-bytes", Files.readString(dir.resolve("video.mp4")));
        assertEquals("thumb-bytes", Files.readString(dir.resolve("thumbnail.jpg")));
        assertEquals("The Vault", Files.readString(dir.resolve("baslik.txt")));
        assertEquals("What stayed?", Files.readString(dir.resolve("aciklama.txt")));
        assertEquals("dark, history", Files.readString(dir.resolve("etiketler.txt")));
        assertTrue(Files.readString(dir.resolve("yukleme-kontrol-listesi.txt")).contains("The Vault"));
        assertEquals(StepStatus.DONE, steps.findByProjectIdOrderByOrderIndexAsc(project.getId()).stream()
                .filter(s -> s.getType() == StepType.PUBLISH).findFirst().orElseThrow().getStatus());
        assertNotNull(projects.getProject(project.getId()).getStockDir());
        // Tekrar stoğa eklemek iş yapmaz; Yayın adımı yeniden koşarsa stokta kalır
        assertEquals(stocked.getStockDir(), stock.addToStock(project.getId()).getStockDir());
        assertEquals(StepStatus.DONE, pipeline.runStep(step(project, StepType.PUBLISH)).getStatus());

        // Sonradan yüklendi: link girilir, stok kopyası silinir
        publication.markPublished(project.getId(), "https://youtu.be/dQw4w9WgXcQ", null);
        var published = projects.getProject(project.getId());
        assertNull(published.getStockDir());
        assertEquals("https://youtu.be/dQw4w9WgXcQ", published.getYoutubeUrl());
        assertFalse(Files.exists(dir), "yayınlanan videonun stok kopyası silinir");
        assertThrows(PipelineInputException.class, () -> stock.addToStock(project.getId()));
    }

    @Test void stockNeedsACheckedPackage() {
        var project = projects.createProject("Stock Early", "stock-early-" + UUID.randomUUID(), null, null);
        assertThrows(PipelineConflict.class, () -> stock.addToStock(project.getId()));
        assertNull(projects.getProject(project.getId()).getStockDir());
    }
}
