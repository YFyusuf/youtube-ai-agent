package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.PipelineStepRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

// Ayrı/atılabilir PostgreSQL ile çalışır (bkz. PipelineIntegrationTest)
// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class PipelineRunnerIntegrationTest {
    @Autowired VideoProjectService projects;
    @Autowired PipelineRunner runner;
    @Autowired PipelineService pipeline;
    @Autowired PipelineState state;
    @Autowired PipelineStepRepository steps;
    @Autowired PublicationService publication;
    @Autowired OutputPaths outputPaths;
    @Autowired MusicService music;
    @MockitoBean AgentGateway agent;

    @Autowired com.curiosity.agent_backend.repository.ChannelRepository channelRepository;

    // Varsayılan kanalın profili (handler'lar bunu agent'a iletir)
    private AgentGateway.ChannelProfile profile() {
        return AgentGateway.ChannelProfile.from(channelRepository.findBySlug("curiosity-of-things").orElseThrow());
    }

    private static final AgentGateway.Review APPROVED = new AgentGateway.Review(true, "OK", List.of(), List.of(), null);

    private VideoProject project() {
        return projects.createProject("Test", UUID.randomUUID().toString(), null, null);
    }

    // Her bölüm için 5 görsel komutu
    private static List<List<String>> fivePrompts(int parts) {
        return java.util.stream.IntStream.rangeClosed(1, parts).mapToObj(p -> java.util.stream.IntStream
                .rangeClosed(1, ScriptPartService.IMAGES_PER_PART).mapToObj(i -> "p" + p + "-" + i).toList()).toList();
    }

    private void mockScript(boolean allowPaid) {
        when(agent.generateScript("Test", "LONG", null, null, profile(), allowPaid)).thenReturn(
                new AgentGateway.Script("Test", "A. B.", true, 1, List.of(), null, null, null));
        when(agent.reviewScript("Test", "A. B.", "LONG", profile(), allowPaid)).thenReturn(APPROVED);
    }

    // Projenin motor durumu + adım durumları (lazy koleksiyona dokunmadan)
    record Snapshot(RunState runState, java.util.Map<StepType, StepStatus> steps) {
        StepStatus of(StepType type) { return steps.get(type); }
    }

    private Snapshot snapshot(Long id) {
        var map = new java.util.EnumMap<StepType, StepStatus>(StepType.class);
        steps.findByProjectIdOrderByOrderIndexAsc(id).forEach(s -> map.put(s.getType(), s.getStatus()));
        return new Snapshot(projects.getProject(id).getRunState(), map);
    }

    // Motor arka planda çalışır; istenen duruma gelene kadar bekle
    private Snapshot await(Long id, Predicate<Snapshot> condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            var current = snapshot(id);
            if (condition.test(current)) return current;
            Thread.sleep(50);
        }
        fail("Beklenen pipeline durumuna ulaşılamadı: " + snapshot(id));
        return null;
    }

    @Test void hybridPausesAfterEachStepUntilApproved() throws Exception {
        var project = project();
        mockScript(false);
        when(agent.splitScript("A. B.", "LONG")).thenReturn(new AgentGateway.Split(List.of("A.", "B."), 2, "auto"));

        runner.start(project.getId());
        var paused = await(project.getId(), p -> p.runState() == RunState.AWAITING_APPROVAL);
        assertEquals(StepStatus.DONE, paused.of(StepType.SCRIPT));
        assertEquals(StepStatus.PENDING, paused.of(StepType.SPLIT));
        assertThrows(PipelineConflict.class, () -> runner.start(project.getId()));

        runner.approve(project.getId());
        paused = await(project.getId(), p -> p.runState() == RunState.AWAITING_APPROVAL
                && p.of(StepType.SPLIT) == StepStatus.DONE);
        assertEquals(StepStatus.PENDING, paused.of(StepType.VISUAL_PROMPTS));
    }

    @Test void autoModeRunsStepsInOrderUntilAStepFails() throws Exception {
        var project = project();
        state.setMode(project.getId(), PipelineMode.AUTO);
        mockScript(false);
        when(agent.splitScript("A. B.", "LONG")).thenReturn(new AgentGateway.Split(List.of("A.", "B."), 2, "auto"));
        when(agent.generateImagePrompts("Test", List.of("A.", "B."), "LONG", ScriptPartService.IMAGES_PER_PART, profile(), false))
                .thenReturn(new AgentGateway.Prompts(fivePrompts(2), null));
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(new AgentGateway.Media("voice"));
        when(agent.generateImage(anyString(), anyString(), anyInt(), any(), eq("LONG"), anyInt(), any())).thenReturn(new AgentGateway.Media("pic"));
        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("video.mp4", 25.0, 3, 3, "h264_nvenc", null, true, 0, null, null, null, 0, 0));
        when(agent.generateMetadata(eq("Test"), anyList(), eq("LONG"), any(), eq(false))).thenReturn(new AgentGateway.Metadata(
                true, 1, List.of(), List.of("A", "B", "C"), "A", "Desc?", List.of("tag"), List.of("#x"), List.of(), null));

        var thumb = java.nio.file.Files.createTempFile("thumb", ".jpg");
        when(agent.generateThumbnails(eq("Test"), eq("A"), anyList(), anyString(), anyString(), eq("LONG"), any(), eq(false)))
                .thenReturn(new AgentGateway.Thumbnails(true, 1, List.of(),
                        List.of(new AgentGateway.ThumbnailCandidate(thumb.toString(), List.of("X"), 0, "left")), "impact.ttf", null));

        when(agent.inspectPackage(anyString(), anyString(), eq(1920), eq(1080), eq("LONG")))
                .thenReturn(new AgentGateway.PackageCheck(true, List.of()));

        runner.start(project.getId());
        // Tam otomatikte bile müzik sorulur: seçilmeden kurgu yapılmaz, motor RENDER'da durur
        var askMusic = await(project.getId(), p -> p.runState() == RunState.IDLE
                && p.of(StepType.RENDER) == StepStatus.WAITING);
        assertEquals(StepStatus.DONE, askMusic.of(StepType.IMAGES));
        verify(agent, never()).render(any());
        var library = java.nio.file.Path.of(outputPaths.musicLibraryDir());
        java.nio.file.Files.createDirectories(library);
        java.nio.file.Files.write(library.resolve("dark-01.mp3"), new byte[]{1});
        assertThrows(PipelineInputException.class, () -> music.select(project.getId(), "../secret.mp3"));
        music.select(project.getId(), "dark-01.mp3");
        runner.start(project.getId());
        var waiting = await(project.getId(), p -> p.runState() == RunState.IDLE
                && p.of(StepType.PUBLISH) == StepStatus.WAITING);
        for (var type : List.of(StepType.SCRIPT, StepType.SPLIT, StepType.VISUAL_PROMPTS, StepType.VOICE,
                StepType.IMAGES, StepType.RENDER, StepType.METADATA, StepType.THUMBNAIL))
            assertEquals(StepStatus.DONE, waiting.of(type), type.name());
        // Tam otomatikte bile video yüklenmeden arşivlenmez: motor PUBLISH'te kullanıcıyı bekler
        assertEquals(StepStatus.PENDING, waiting.of(StepType.ARCHIVE));

        publication.markPublished(project.getId(), "https://youtu.be/dQw4w9WgXcQ", null);
        java.nio.file.Files.createDirectories(java.nio.file.Path.of(outputPaths.archiveRoot()));
        runner.start(project.getId());
        var archived = await(project.getId(), p -> p.runState() == RunState.IDLE
                && p.of(StepType.ARCHIVE) == StepStatus.DONE);
        assertEquals(StepStatus.DONE, archived.of(StepType.PUBLISH));
        // Tüm hat bitti: proje arşivde, yerel klasör yok
        var finished = projects.getProject(project.getId());
        assertEquals(StepStatus.DONE, finished.getOverallStatus());
        assertNotNull(finished.getArchiveDir());
        assertFalse(java.nio.file.Files.exists(java.nio.file.Path.of(outputPaths.projectDirectory(finished))));
        // Kurguya part'lar sırayla, formatın çözünürlüğüyle gider
        verify(agent).render(argThat(job -> job.parts().size() == 2 && job.width() == 1920
                && job.height() == 1080 && job.outputFile().endsWith("/final/video.mp4")
                && job.workDir().endsWith("/render") && job.musicFile().endsWith("/assets/library/music/dark-01.mp3")));
    }

    @Test void shortProjectSendsItsFormatToEveryGenerationStep() throws Exception {
        var project = projects.createProject("Test", UUID.randomUUID().toString(), null, VideoFormat.SHORT);
        state.setMode(project.getId(), PipelineMode.AUTO);
        when(agent.generateScript("Test", "SHORT", null, null, profile(), false)).thenReturn(
                new AgentGateway.Script("Test", "A. B.", true, 1, List.of(), null, null, null));
        when(agent.reviewScript("Test", "A. B.", "SHORT", profile(), false)).thenReturn(APPROVED);
        when(agent.splitScript("A. B.", "SHORT")).thenReturn(new AgentGateway.Split(List.of("A.", "B."), 2, "auto"));
        when(agent.generateImagePrompts("Test", List.of("A.", "B."), "SHORT", ScriptPartService.IMAGES_PER_PART, profile(), false))
                .thenReturn(new AgentGateway.Prompts(fivePrompts(2), null));
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(new AgentGateway.Media("voice"));
        when(agent.generateImage(anyString(), anyString(), anyInt(), any(), eq("SHORT"), anyInt(), any())).thenReturn(new AgentGateway.Media("pic"));
        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("video.mp4", 40.0, 2, 2, "h264_nvenc", null, false, 6, "whisper", "cpu", null, 0, 0));
        // METADATA taklit edilmedi: motor orada durur, önceki adımlar yeter
        music.select(project.getId(), MusicService.NONE);   // müziksiz: kurgu beklemeden geçer

        runner.start(project.getId());
        var stopped = await(project.getId(), p -> p.runState() == RunState.IDLE
                && p.of(StepType.METADATA) == StepStatus.FAILED);
        assertEquals(StepStatus.DONE, stopped.of(StepType.RENDER));
        // Kurguya dikey çözünürlük, Short formatı ve altyazı için part metinleri gider
        verify(agent).render(argThat(job -> "SHORT".equals(job.format()) && job.width() == 1080
                && job.height() == 1920 && job.parts().get(0).text().equals("A.")
                && job.parts().get(1).text().equals("B.") && job.musicFile() == null));
        var renderLog = steps.findByProjectIdOrderByOrderIndexAsc(project.getId()).stream()
                .filter(s -> s.getType() == StepType.RENDER).findFirst().orElseThrow().getLog();
        assertTrue(renderLog.contains("Altyazı: 6 satır, zamanlama: Whisper") && renderLog.contains("[işlemci"), renderLog);
    }

    @Test void paidApiIsUsedOnlyAfterExplicitApprovalAndOnlyForThatStep() throws Exception {
        var project = project();
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenThrow(new AgentException.PaidApiApprovalRequired(null));
        mockScript(true);

        runner.start(project.getId());
        var waiting = await(project.getId(), p -> p.runState() == RunState.AWAITING_PAID_APPROVAL);
        assertEquals(StepStatus.FAILED, waiting.of(StepType.SCRIPT));
        verify(agent, never()).generateScript("Test", "LONG", null, null, profile(), true);

        runner.approvePaid(project.getId());
        var paused = await(project.getId(), p -> p.runState() == RunState.AWAITING_APPROVAL);
        assertEquals(StepStatus.DONE, paused.of(StepType.SCRIPT));
        verify(agent, times(1)).generateScript("Test", "LONG", null, null, profile(), true);
    }

    @Test void stopFinishesCurrentStepThenHaltsAndBlocksManualRuns() throws Exception {
        var project = project();
        state.setMode(project.getId(), PipelineMode.AUTO);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return new AgentGateway.Script("Test", "A. B.", true, 1, List.of(), null, null, null);
        });
        when(agent.reviewScript("Test", "A. B.", "LONG", profile(), false)).thenReturn(APPROVED);

        runner.start(project.getId());
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        var split = project.getSteps().stream().filter(s -> s.getType() == StepType.SPLIT).findFirst().orElseThrow().getId();
        assertThrows(PipelineConflict.class, () -> pipeline.runStep(split));
        runner.stop(project.getId());
        release.countDown();

        var stopped = await(project.getId(), p -> p.runState() == RunState.IDLE
                && p.of(StepType.SCRIPT) == StepStatus.DONE);
        assertEquals(StepStatus.PENDING, stopped.of(StepType.SPLIT));
        verify(agent, never()).splitScript(anyString(), anyString());
    }
}
