package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.*;
import com.curiosity.agent_backend.domain.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import com.curiosity.agent_backend.repository.PipelineStepRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

// Run against a disposable PostgreSQL database selected via SPRING_DATASOURCE_URL.
// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class PipelineIntegrationTest {
    @Autowired VideoProjectService projects;
    @Autowired PipelineService pipeline;
    @Autowired PipelineState state;
    @Autowired ScriptPartService parts;
    @Autowired MediaService media;
    @MockitoBean AgentGateway agent;

    @Autowired com.curiosity.agent_backend.repository.ChannelRepository channelRepository;

    // Varsayılan kanalın profili (handler'lar bunu agent'a iletir)
    private AgentGateway.ChannelProfile profile() {
        return AgentGateway.ChannelProfile.from(channelRepository.findBySlug("curiosity-of-things").orElseThrow());
    }
    @Autowired PipelineStepRepository steps;

    // Her bölüme IMAGES_PER_PART komut: "base-1" ... "base-5"
    private static List<List<String>> prompts(String... bases) {
        return java.util.Arrays.stream(bases).map(base -> java.util.stream.IntStream
                .rangeClosed(1, ScriptPartService.IMAGES_PER_PART).mapToObj(i -> base + "-" + i).toList()).toList();
    }

    private ScriptPart splitOne(VideoProject project, String script) {
        state.saveScript(id(project, StepType.SCRIPT), script);
        when(agent.splitScript(script, "LONG")).thenReturn(new AgentGateway.Split(List.of(script), 1, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.SPLIT)).getStatus());
        return parts.getParts(project.getId()).getFirst();
    }

    @Test void changedScriptBlocksOldPartsUntilNewSplitSucceeds(@TempDir Path directory) throws Exception {
        var project = project();
        var old = splitOne(project, "Old.");
        var file = Files.writeString(directory.resolve("voice.wav"), "original");
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(file.toString()));
        media.regenerateAudio(old.getId());
        var completed = steps.findByProjectIdOrderByOrderIndexAsc(project.getId());
        completed.forEach(s -> s.setStatus(StepStatus.DONE));
        steps.saveAll(completed);

        state.saveScript(id(project, StepType.SCRIPT), "New.");
        for (var step : steps.findByProjectIdOrderByOrderIndexAsc(project.getId())) {
            assertEquals(step.getType() == StepType.SCRIPT ? StepStatus.DONE : StepStatus.PENDING,
                    step.getStatus(), step.getType().name());
        }
        when(agent.splitScript("New.", "LONG")).thenReturn(new AgentGateway.Split(List.of(), 0, "auto"),
                new AgentGateway.Split(List.of("New."), 1, "auto"));
        var split = id(project, StepType.SPLIT);
        assertEquals(StepStatus.FAILED, pipeline.runStep(split).getStatus());
        clearInvocations(agent);
        assertTrue(parts.getParts(project.getId()).isEmpty());
        // SPLIT bitmeden medya adımları hiç başlamaz (ön koşul kuralı)
        for (var type : List.of(StepType.VOICE, StepType.VISUAL_PROMPTS, StepType.IMAGES)) {
            var stepId = id(project, type);
            assertThrows(PipelineConflict.class, () -> pipeline.runStep(stepId));
        }
        assertThrows(PipelineConflict.class, () -> parts.updatePart(old.getId(), "Wrong."));
        assertThrows(PipelineConflict.class, () -> media.regenerateAudio(old.getId()));
        verifyNoInteractions(agent);
        assertEquals(StepStatus.DONE, pipeline.runStep(split).getStatus());
        var current = parts.getParts(project.getId()).getFirst();
        assertEquals("New.", current.getText());
        assertNull(current.getAudioFile());
        assertEquals("original", Files.readString(file));
    }

    @Test void generatedPromptsExpireWithTextButManualImagePromptSurvives() {
        var project = project();
        var part = splitOne(project, "First.");
        parts.applyPrompts(project.getId(), prompts("auto"));
        var images = parts.imagesOf(part.getId());
        assertEquals(List.of(1, 2, 3, 4, 5), images.stream().map(PartImage::getOrderIndex).toList());
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull(), eq("LONG"), anyInt(), any()))
                .thenReturn(new AgentGateway.Media("pic"));
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("voice"));
        images.forEach(i -> media.regenerateImage(i.getId()));
        verify(agent).generateImage("auto-3", outputPaths.directory(projects.getProject(project.getId()), "images"),
                1, null, "LONG", 3, profile());
        media.regenerateAudio(part.getId());
        // 2. görselin komutu elle yazıldı
        media.regenerateImage(parts.updateImagePrompt(images.get(1).getId(), "manual").getId());

        // Metin değişti: ses ve modelin yazdığı komutlar geçersiz, elle yazılan kalır
        assertNull(parts.updatePart(part.getId(), "Second.").getAudioFile());
        var after = parts.imagesOf(part.getId());
        assertNull(after.get(0).getPrompt());
        assertNull(after.get(0).getFile());
        assertEquals("manual", after.get(1).getPrompt());
        assertEquals("pic", after.get(1).getFile());

        // VISUAL_PROMPTS tekrar: elle yazılan ezilmez
        parts.applyPrompts(project.getId(), prompts("replacement"));
        after = parts.imagesOf(part.getId());
        assertEquals("replacement-1", after.get(0).getPrompt());
        assertEquals("manual", after.get(1).getPrompt());

        // Hepsi elle yazıldıysa VISUAL_PROMPTS modeli çağırmadan biter
        for (var image : after) parts.updateImagePrompt(image.getId(), "m" + image.getOrderIndex());
        clearInvocations(agent);
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.VISUAL_PROMPTS)).getStatus());
        verifyNoInteractions(agent);
    }

    @Test void failedRegenerationNeverRestoresDoneOrDiscardsPriorFile(@TempDir Path directory) throws Exception {
        var project = project();
        var part = splitOne(project, "First.");
        parts.applyPrompts(project.getId(), prompts("scene"));
        complete(project, StepType.VISUAL_PROMPTS); // IMAGES'in ön koşulu
        var audio = Files.writeString(directory.resolve("audio.wav"), "original");
        var image = directory.resolve("missing.jpg");
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(audio.toString())).thenThrow(new AgentException());
        var made = new AgentGateway.Media(image.toString());
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull(), eq("LONG"), anyInt(), any()))
                .thenReturn(made, made, made, made, made, new AgentGateway.Media(""));
        var firstImage = parts.imagesOf(part.getId()).getFirst().getId();

        var voice = id(project, StepType.VOICE);
        assertEquals(StepStatus.DONE, pipeline.runStep(voice).getStatus());
        assertThrows(AgentException.class, () -> media.regenerateAudio(part.getId()));
        assertEquals(StepStatus.FAILED, state.getStep(voice).getStatus());

        var imagesStep = id(project, StepType.IMAGES);
        var ran = pipeline.runStep(imagesStep);
        assertEquals(StepStatus.DONE, ran.getStatus(), ran.getLog());
        assertTrue(ran.getLog().contains("5 görsel hazır"), ran.getLog());
        assertThrows(AgentException.class, () -> media.regenerateImage(firstImage));
        var failed = state.getStep(imagesStep);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertNotNull(failed.getFinishedAt());

        var retained = parts.getParts(project.getId()).getFirst();
        assertEquals(audio.toString(), retained.getAudioFile());
        assertEquals(image.toString(), parts.imagesOf(part.getId()).getFirst().getFile());
        assertEquals("original", Files.readString(audio));
        assertEquals(StepStatus.FAILED, projects.getProject(project.getId()).getOverallStatus());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void unexpectedFailureIsTraceableWithoutPersistingOrLoggingItsMessage(CapturedOutput output) {
        var project = project();
        var step = id(project, StepType.SCRIPT);
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenThrow(new IllegalArgumentException("PRIVATE-SENTINEL"));
        var failed = pipeline.runStep(step);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertFalse(failed.getLog().contains("PRIVATE-SENTINEL"));
        assertTrue(output.getAll().contains("project=" + project.getId() + " step=" + step));
        assertTrue(output.getAll().contains("exception=java.lang.IllegalArgumentException"));
        assertFalse(output.getAll().contains("PRIVATE-SENTINEL"));
    }


    private VideoProject project() {
        return projects.createProject("Test", UUID.randomUUID().toString(), null, null);
    }

    private Long id(VideoProject project, StepType type) {
        return project.getSteps().stream().filter(s -> s.getType() == type).findFirst().orElseThrow().getId();
    }

    // Ön koşul adımlarını test için "bitti" işaretler
    private void complete(VideoProject project, StepType... types) {
        var all = steps.findByProjectIdOrderByOrderIndexAsc(project.getId());
        all.stream().filter(s -> java.util.Arrays.asList(types).contains(s.getType()))
                .forEach(s -> s.setStatus(StepStatus.DONE));
        steps.saveAll(all);
    }

    @Autowired MetadataService metadataService;
    @Autowired OutputPaths outputPaths;

    @Test void metadataIsStoredWrittenToFileAndEditable(@TempDir Path directory) throws Exception {
        var project = project();
        var part = splitOne(project, "Only.");
        var voice = Files.writeString(directory.resolve("v.wav"), "x");
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(voice.toString()));
        media.regenerateAudio(part.getId());
        complete(project, StepType.VOICE);
        var metadataStep = id(project, StepType.METADATA);

        // Kurallara uymayan sonuç: adım hata sebebiyle düşer, hiçbir şey kaydedilmez
        when(agent.generateMetadata(eq("Test"), anyList(), eq("LONG"), any(), eq(false))).thenReturn(new AgentGateway.Metadata(
                false, 3, List.of("Açıklama açık bir soruyla ('?') bitmeli."), null, null, null, null, null, null, null));
        var failed = pipeline.runStep(metadataStep);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertTrue(failed.getLog().contains("soruyla"), failed.getLog());
        assertNull(projects.getProject(project.getId()).getMetadata());

        when(agent.generateMetadata(eq("Test"), anyList(), eq("LONG"), any(), eq(false))).thenReturn(new AgentGateway.Metadata(
                true, 1, List.of(), List.of("First Title", "Second Title", "Third Title"), "First Title",
                "Hook line.\n\n0:00 Start\n\n#darkhistory", List.of("dark history", "mystery"), List.of("#darkhistory"),
                List.of(new AgentGateway.Chapter(0, "0:00", "Start")), null));
        assertEquals(StepStatus.DONE, pipeline.runStep(metadataStep).getStatus());
        var stored = projects.getProject(project.getId()).getMetadata();
        assertEquals("First Title", stored.getTitle());
        assertEquals(List.of("First Title", "Second Title", "Third Title"), stored.titleOptionList());
        var file = Path.of(outputPaths.metadataFile(projects.getProject(project.getId())));
        assertTrue(Files.readString(file).contains("\"First Title\""));

        // Kullanıcı ikinci adayı seçip etiket ekliyor; kapak adımı yeniden üretilmeli
        complete(project, StepType.THUMBNAIL);
        metadataService.update(project.getId(), "Second Title", "Edited?", List.of("dark history", " new tag ", "new tag"));
        var edited = projects.getProject(project.getId()).getMetadata();
        assertEquals("Second Title", edited.getTitle());
        assertEquals(List.of("dark history", "new tag"), edited.tagList());
        assertTrue(Files.readString(file).contains("Second Title"));
        assertEquals(StepStatus.PENDING, state.getStep(id(project, StepType.THUMBNAIL)).getStatus());
        assertThrows(PipelineInputException.class,
                () -> metadataService.update(project.getId(), "x".repeat(101), "d", List.of()));
    }

    @Autowired ThumbnailService thumbnailService;

    @Test void thumbnailCandidatesAreStoredSelectableAndPublishedToFinal() throws Exception {
        var project = project();
        // Başlık olmadan kapak üretilmez
        complete(project, StepType.VOICE, StepType.METADATA);
        var thumbStep = id(project, StepType.THUMBNAIL);
        var noTitle = pipeline.runStep(thumbStep);
        assertEquals(StepStatus.FAILED, noTitle.getStatus());
        assertTrue(noTitle.getLog().contains("METADATA"), noTitle.getLog());

        metadataService.store(project.getId(), new VideoMetadata("The Title", List.of("The Title"), "D?", List.of("t")));
        var dir = Path.of(outputPaths.finalVideo(projects.getProject(project.getId()))).resolveSibling("thumbnails");
        Files.createDirectories(dir);
        var files = new java.util.ArrayList<String>();
        for (int i = 1; i <= 3; i++)
            files.add(Files.writeString(dir.resolve("thumbnail-0" + i + ".jpg"), "image-" + i).toString());
        when(agent.generateThumbnails(eq("Test"), eq("The Title"), anyList(), anyString(), anyString(), eq("LONG"), any(), eq(false)))
                .thenReturn(new AgentGateway.Thumbnails(true, 1, List.of(), files.stream()
                        .map(f -> new AgentGateway.ThumbnailCandidate(f, List.of("A", "B"), 2, "right")).toList(),
                        "impact.ttf", null));
        assertEquals(StepStatus.DONE, pipeline.runStep(thumbStep).getStatus());
        var finalThumb = Path.of(outputPaths.finalThumbnail(projects.getProject(project.getId())));
        assertEquals("image-1", Files.readString(finalThumb));

        // Kullanıcı 2. adayı seçer: final kapak değişir, yayın paketi sıfırlanır
        complete(project, StepType.PUBLISH);
        thumbnailService.select(project.getId(), 2);
        assertEquals("image-2", Files.readString(finalThumb));
        assertEquals(2, projects.getProject(project.getId()).getThumbnailSelected());
        assertEquals(StepStatus.PENDING, state.getStep(id(project, StepType.PUBLISH)).getStatus());
        assertTrue(thumbnailService.candidate(project.getId(), 3).isPresent());
        assertTrue(thumbnailService.candidate(project.getId(), 4).isEmpty());
        assertThrows(PipelineInputException.class, () -> thumbnailService.select(project.getId(), 4));
    }

    @Autowired PublicationService publicationService;

    @Test void publishChecksThePackageWaitsForTheUserAndValidatesLinks() throws Exception {
        var project = project();
        complete(project, StepType.RENDER, StepType.METADATA, StepType.THUMBNAIL);
        metadataService.store(project.getId(), new VideoMetadata("Title", List.of("Title"), "Desc?", List.of("tag")));
        var publish = id(project, StepType.PUBLISH);
        // Paket bitmeden link girilemez
        assertThrows(PipelineConflict.class,
                () -> publicationService.markPublished(project.getId(), "https://youtu.be/dQw4w9WgXcQ", null));

        when(agent.inspectPackage(anyString(), anyString(), eq(1920), eq(1080), eq("LONG")))
                .thenReturn(new AgentGateway.PackageCheck(false, List.of("Videoda ses yok.")));
        var failed = pipeline.runStep(publish);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertTrue(failed.getLog().contains("Videoda ses yok."), failed.getLog());

        when(agent.inspectPackage(anyString(), anyString(), eq(1920), eq(1080), eq("LONG")))
                .thenReturn(new AgentGateway.PackageCheck(true, List.of()));
        assertEquals(StepStatus.WAITING, pipeline.runStep(publish).getStatus());
        var checklist = Path.of(outputPaths.finalVideo(projects.getProject(project.getId())))
                .resolveSibling("yukleme-kontrol-listesi.txt");
        assertTrue(Files.readString(checklist).contains("Değiştirilmiş veya yapay içerik: EVET"));

        for (var bad : List.of("https://example.com/v", "youtube.com/watch?v=short", ""))
            assertThrows(PipelineInputException.class, () -> publicationService.markPublished(project.getId(), bad, null));
        assertThrows(PipelineInputException.class, () -> publicationService.markPublished(project.getId(),
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://instagram.com/someone"));

        publicationService.markPublished(project.getId(), "https://www.youtube.com/shorts/dQw4w9WgXcQ",
                "https://www.instagram.com/reel/AbC123/");
        var published = projects.getProject(project.getId());
        assertEquals("https://www.instagram.com/reel/AbC123/", published.getInstagramUrl());
        assertNotNull(published.getPublishedAt());
        assertEquals(StepStatus.DONE, state.getStep(publish).getStatus());
        // Yayınlanmış videoda adım tekrar koşarsa paket yeniden istenmez
        assertEquals(StepStatus.DONE, pipeline.runStep(publish).getStatus());
    }

    @Test void archiveCopiesVerifiesRewritesPathsAndOnlyThenCleansTheSsd() throws Exception {
        var project = project();
        var part = splitOne(project, "Only.");
        parts.applyPrompts(project.getId(), prompts("scene"));
        var local = Path.of(outputPaths.projectDirectory(projects.getProject(project.getId())));
        var audio = Files.createDirectories(local.resolve("audio")).resolve("part-01.wav");
        var image = Files.createDirectories(local.resolve("images")).resolve("part-01-01.jpg");
        Files.writeString(audio, "voice");
        Files.writeString(image, "picture");
        when(agent.generateTts(anyString(), anyString(), anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(audio.toString()));
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull(), eq("LONG"), anyInt(), any()))
                .thenReturn(new AgentGateway.Media(image.toString()));
        media.regenerateAudio(part.getId());
        parts.imagesOf(part.getId()).forEach(i -> media.regenerateImage(i.getId()));
        Files.writeString(Files.createDirectories(local.resolve("final")).resolve("video.mp4"), "video");
        var thumbs = Files.createDirectories(local.resolve("final/thumbnails"));
        thumbnailService.store(project.getId(), List.of(Files.writeString(thumbs.resolve("thumbnail-01.jpg"), "t1").toString()));
        Files.writeString(Files.createDirectories(local.resolve("render/clips")).resolve("clip.mp4"), "cache");
        complete(project, StepType.SPLIT, StepType.VISUAL_PROMPTS, StepType.VOICE, StepType.IMAGES, StepType.RENDER,
                StepType.METADATA, StepType.THUMBNAIL, StepType.PUBLISH);
        var archiveStep = id(project, StepType.ARCHIVE);

        // Drive yoksa: adım durur, SSD'ye dokunulmaz
        var root = Path.of(outputPaths.archiveRoot());
        if (Files.exists(root)) try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
        var noDrive = pipeline.runStep(archiveStep);
        assertEquals(StepStatus.FAILED, noDrive.getStatus());
        assertTrue(noDrive.getLog().contains("Hiçbir dosya silinmedi"), noDrive.getLog());
        assertTrue(Files.exists(audio));

        Files.createDirectories(root);
        var done = pipeline.runStep(archiveStep);
        assertEquals(StepStatus.DONE, done.getStatus(), done.getLog());
        var archived = projects.getProject(project.getId());
        var target = Path.of(archived.getArchiveDir());
        assertEquals("voice", Files.readString(target.resolve("audio/part-01.wav")));
        assertEquals("video", Files.readString(target.resolve("final/video.mp4")));
        assertTrue(Files.readString(target.resolve("script/script.md")).contains("Only."));
        var partsJson = Files.readString(target.resolve("script/parts.json"));
        assertTrue(partsJson.contains("\"part-01.wav\"") && partsJson.contains("\"part-01-01.jpg\""), partsJson);
        assertFalse(Files.exists(target.resolve("render")), "kurgu ara dosyaları arşive gitmez");
        assertFalse(Files.exists(local), "doğrulanmış arşivden sonra SSD temizlenir");
        // Önizlemeler arşivden okunur
        var movedPart = parts.getParts(project.getId()).getFirst();
        assertTrue(Path.of(movedPart.getAudioFile()).startsWith(target), movedPart.getAudioFile());
        assertTrue(media.audioFile(movedPart.getId()).isPresent());
        var movedImage = parts.imagesOf(movedPart.getId()).getFirst();
        assertTrue(Path.of(movedImage.getFile()).startsWith(target), movedImage.getFile());
        assertTrue(media.imageFile(movedImage.getId()).isPresent());
        assertTrue(thumbnailService.candidate(project.getId(), 1).isPresent());
        assertEquals(target.resolve("final/video.mp4"), Path.of(outputPaths.finalVideo(archived)));
        // Tekrar çalışırsa iş yapmadan biter
        assertEquals(StepStatus.DONE, pipeline.runStep(archiveStep).getStatus());
    }

    @Test void renderReportsMissingMediaWithoutCallingAgent() {
        var project = project();
        splitOne(project, "Only.");
        complete(project, StepType.VOICE, StepType.IMAGES, StepType.VISUAL_PROMPTS);
        var render = pipeline.runStep(id(project, StepType.RENDER));
        assertEquals(StepStatus.FAILED, render.getStatus());
        assertTrue(render.getLog().contains("ses yok"), render.getLog());
        verify(agent, never()).render(any());
    }

    @Test void rejectDuplicateAndUnsupportedStep() {
        var project = project();
        assertThrows(PipelineConflict.class, () -> projects.createProject("Other", project.getFolderName().toUpperCase(), null, null));
        assertThrows(PipelineConflict.class, () -> projects.updateFolderName(project().getId(), project.getFolderName()));
        // Ön koşulları bitmemiş adım çalışmaz
        var publish = id(project, StepType.PUBLISH);
        assertThrows(PipelineConflict.class, () -> pipeline.runStep(publish));
        complete(project, StepType.RENDER, StepType.METADATA, StepType.THUMBNAIL);
        // PUBLISH henüz uygulanmadı
        assertEquals(StepStatus.FAILED, pipeline.runStep(publish).getStatus());
        assertEquals(StepStatus.FAILED, projects.getProject(project.getId()).getOverallStatus());
        verifyNoInteractions(agent);
    }

    @Test void failedValidationKeepsEditableDraftWithoutCallingReview() {
        var project = project();
        var script = id(project, StepType.SCRIPT);
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenReturn(new AgentGateway.Script(
                "Test", "Draft.", false, 3, List.of("too short"), null, null, null));
        assertEquals(StepStatus.FAILED, pipeline.runStep(script).getStatus());
        assertEquals("Draft.", projects.getProject(project.getId()).getRawScript());
        verify(agent, never()).reviewScript(anyString(), anyString(), anyString(), any(), anyBoolean());
        assertEquals(StepStatus.DONE, state.saveScript(script, "Edited draft.").getStatus());
    }

    @Test void scriptStepIncludesEditorReview() {
        var project = project();
        var script = id(project, StepType.SCRIPT);
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenReturn(new AgentGateway.Script(
                "Test", "Good.", true, 2, List.of(), null, null, List.of(List.of("Başlık var: \"# Title\""))));
        when(agent.reviewScript("Test", "Good.", "LONG", profile(), false)).thenReturn(
                new AgentGateway.Review(false, "Zayıf kapanış", List.of("soru zorlama"), List.of(), null));
        // Editör reddetti: senaryo notlarıyla bir kez yeniden yazılır
        var revision = new AgentGateway.ScriptRevision("Good.", List.of("soru zorlama"));
        when(agent.generateScript("Test", "LONG", null, revision, profile(), false)).thenReturn(new AgentGateway.Script(
                "Test", "Better.", true, 1, List.of(), null, null, List.of()));
        when(agent.reviewScript("Test", "Better.", "LONG", profile(), false)).thenReturn(
                new AgentGateway.Review(true, "Kapanış güçlendi", List.of(), List.of(), null));
        var done = pipeline.runStep(script);
        assertEquals(StepStatus.DONE, done.getStatus());
        assertEquals("Better.", projects.getProject(project.getId()).getRawScript());
        assertTrue(done.getLog().contains("Deneme 1 kurala takıldı: Başlık var"), done.getLog());
        assertTrue(done.getLog().contains("Editör onaylamadı: Zayıf kapanış"), done.getLog());
        assertTrue(done.getLog().contains("yeniden yazıldı (tur 2)"), done.getLog());
        assertTrue(done.getLog().contains("Editör onayladı: Kapanış güçlendi"), done.getLog());

        // İkinci tur da reddedilirse adım FAILED, son versiyon düzenlenmek üzere kalır
        when(agent.reviewScript("Test", "Better.", "LONG", profile(), false)).thenReturn(
                new AgentGateway.Review(false, "Hâlâ zayıf", List.of("gerilim düşüyor"), List.of(), null));
        var failed = pipeline.runStep(script);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertEquals("Better.", projects.getProject(project.getId()).getRawScript());
        verify(agent, times(2)).generateScript("Test", "LONG", null, revision, profile(), false);
    }

    @Test void channelProfileReachesTheAgentForEveryWritingStep() {
        // Curiosity'den farklı konseptte bir kanal (ses kontrolünü atlamak için doğrudan kaydedilir)
        var channel = new Channel();
        channel.setSlug("tiny-" + UUID.randomUUID().toString().substring(0, 8));
        channel.setName("Tiny Wonders");
        channel.setVoiceFile("x.wav");
        channel.setTone("- Ton: neşeli");
        channel.setQuestionEnding(false);
        channelRepository.save(channel);
        var project = projects.createProject("Test", UUID.randomUUID().toString(), channel.getId(), null);
        java.util.function.Predicate<AgentGateway.ChannelProfile> tiny = p -> p != null
                && "Tiny Wonders".equals(p.name()) && "- Ton: neşeli".equals(p.tone())
                && Boolean.FALSE.equals(p.questionEnding()) && p.visualStyle() == null;
        when(agent.generateScript(eq("Test"), eq("LONG"), isNull(), isNull(), argThat(tiny::test), eq(false)))
                .thenReturn(new AgentGateway.Script("Test", "Good.", true, 1, List.of(), null, null, null));
        when(agent.reviewScript(eq("Test"), eq("Good."), eq("LONG"), argThat(tiny::test), eq(false)))
                .thenReturn(new AgentGateway.Review(true, "OK", List.of(), List.of(), null));
        var ran = pipeline.runStep(id(project, StepType.SCRIPT));
        assertEquals(StepStatus.DONE, ran.getStatus(), ran.getLog());
    }

    @Test void fastEditShortPlansBeatsMixesStockAndAiImagesAndAcceptsUploads(@TempDir Path directory) throws Exception {
        var channel = new Channel();
        channel.setSlug("fast-" + UUID.randomUUID().toString().substring(0, 8));
        channel.setName("Fast Channel");
        channel.setVoiceFile("x.wav");
        channel.setEditStyle("FAST");
        channelRepository.save(channel);
        var project = projects.createProject("Test", UUID.randomUUID().toString(), channel.getId(), VideoFormat.SHORT);
        state.saveScript(id(project, StepType.SCRIPT), "One two three four. Five six seven eight.");
        when(agent.splitScript(anyString(), eq("SHORT"))).thenReturn(
                new AgentGateway.Split(List.of("One two three four. Five six seven eight."), 1, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.SPLIT)).getStatus());

        // Vuruş planı: model yapay/gerçek seçti
        when(agent.planBeats(eq("Test"), anyList(), any(), eq(false))).thenReturn(new AgentGateway.BeatPlan(List.of(List.of(
                new AgentGateway.Beat("One two three four.", "ai", "a door in fog", null),
                new AgentGateway.Beat("Five six", "stock", null, "old lighthouse"),
                new AgentGateway.Beat("seven eight.", "stock", null, "stormy sea"))), null));
        var planned = pipeline.runStep(id(project, StepType.VISUAL_PROMPTS));
        assertEquals(StepStatus.DONE, planned.getStatus(), planned.getLog());
        assertTrue(planned.getLog().contains("3 vuruş (1 yapay görsel, 2 gerçek fotoğraf)"), planned.getLog());
        verify(agent, never()).generateImagePrompts(anyString(), anyList(), anyString(), anyInt(), any(), anyBoolean());
        var part = parts.getParts(project.getId()).getFirst();
        var beats = parts.imagesOf(part.getId());
        assertEquals(List.of("AI", "STOCK", "STOCK"), beats.stream().map(PartImage::getSource).toList());
        assertEquals("Five six", beats.get(1).getBeatText());
        assertEquals("old lighthouse", beats.get(1).getQuery());

        // Görseller: yapay -> Flux, gerçek -> Pexels; aynı fotoğraf iki kez kullanılmaz
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull(), eq("SHORT"), eq(1), any()))
                .thenReturn(new AgentGateway.Media("ai.jpg"));
        when(agent.stockImage(eq("old lighthouse"), anyString(), eq(1), eq(2), anyList(), isNull()))
                .thenReturn(new AgentGateway.StockImage("stock-2.jpg", "100", "Ann / Pexels"));
        when(agent.stockImage(eq("stormy sea"), anyString(), eq(1), eq(3), eq(List.of("100")), isNull()))
                .thenReturn(new AgentGateway.StockImage("stock-3.jpg", "200", "Bob / Pexels"));
        var imaged = pipeline.runStep(id(project, StepType.IMAGES));
        assertEquals(StepStatus.DONE, imaged.getStatus(), imaged.getLog());
        var imaged2 = parts.imagesOf(part.getId());
        assertEquals("Ann / Pexels", imaged2.get(1).getCredit());

        // "Başka görsel": şu anki fotoğraf da atlanır
        when(agent.stockImage(eq("old lighthouse"), anyString(), eq(1), eq(2), argThat(l -> l.contains("100") && l.contains("200")), isNull()))
                .thenReturn(new AgentGateway.StockImage("stock-2b.jpg", "300", "Cem / Pexels"));
        assertEquals("300", media.regenerateImage(imaged2.get(1).getId()).getStockId());

        // Kendi görselini yükle: kaynak UPLOAD, dosya projenin images klasöründe; yeniden üretilmez
        var png = directory.resolve("mine.png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png.toFile());
        try (var in = Files.newInputStream(png)) {
            var uploaded = media.uploadImage(imaged2.get(2).getId(), in, "Mine.PNG", Files.size(png));
            assertEquals("UPLOAD", uploaded.getSource());
            assertTrue(uploaded.getFile().contains("/images/part-01-03-upload-"), uploaded.getFile());
            assertTrue(Files.isRegularFile(Path.of(uploaded.getFile())));
        }
        assertThrows(PipelineInputException.class, () -> media.regenerateImage(imaged2.get(2).getId()));
        try (var in = new java.io.ByteArrayInputStream("not an image".getBytes())) {
            assertThrows(PipelineInputException.class, () -> media.uploadImage(imaged2.get(0).getId(), in, "x.jpg", 12));
        }
        // Vuruşu yapay görsele çevirmek komut ister
        assertThrows(PipelineInputException.class, () -> parts.updateBeatImage(imaged2.get(1).getId(), "AI", " ", null));
        var switched = parts.updateBeatImage(imaged2.get(1).getId(), "AI", "a lighthouse in a storm", null);
        assertEquals("AI", switched.getSource());
        assertNull(switched.getFile());
    }

    @Test void sameStepCannotRunTwiceWhileAgentIsBusy() throws Exception {
        var project = project();
        Long id = id(project, StepType.SCRIPT);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(agent.generateScript("Test", "LONG", null, null, profile(), false)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            entered.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return new AgentGateway.Script("Test", "Hello.", true, 1, List.of(), null, null, null);
        });
        // SCRIPT adımı incelemeyi de yapar
        when(agent.reviewScript("Test", "Hello.", "LONG", profile(), false)).thenReturn(new AgentGateway.Review(true, "OK", List.of(), List.of(), null));
        try (var worker = Executors.newSingleThreadExecutor()) {
            var run = worker.submit(() -> pipeline.runStep(id));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertThrows(PipelineConflict.class, () -> pipeline.runStep(id));
                assertThrows(PipelineConflict.class, () -> state.saveScript(id, "Changed."));
                assertEquals(StepStatus.RUNNING, projects.getProject(project.getId()).getOverallStatus());
            } finally {
                release.countDown();
            }
            assertEquals(StepStatus.DONE, run.get(10, TimeUnit.SECONDS).getStatus());
            assertEquals("Hello.", projects.getProject(project.getId()).getRawScript());
            verify(agent).generateScript("Test", "LONG", null, null, profile(), false);
        }
    }

    @Test void partialMediaFailureCanRetryAndManualEditsInvalidateOnlyAffectedOutputs() {
        var project = project();
        var splitId = id(project, StepType.SPLIT);
        assertThrows(PipelineConflict.class, () -> pipeline.runStep(splitId)); // senaryo yok
        state.saveScript(id(project, StepType.SCRIPT), "A. B.");
        when(agent.splitScript("A. B.", "LONG")).thenReturn(new AgentGateway.Split(List.of("A.", "B."), 2, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(splitId).getStatus());
        when(agent.generateImagePrompts("Test", List.of("A.", "B."), "LONG", ScriptPartService.IMAGES_PER_PART, profile(), false))
                .thenReturn(new AgentGateway.Prompts(prompts("one", "two"), null));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.VISUAL_PROMPTS)).getStatus());
        when(agent.generateImage(anyString(), anyString(), anyInt(), isNull(), eq("LONG"), anyInt(), any()))
                .thenReturn(new AgentGateway.Media("pic"));
        var imagesRun = pipeline.runStep(id(project, StepType.IMAGES));
        assertEquals(StepStatus.DONE, imagesRun.getStatus());
        assertTrue(imagesRun.getLog().contains("10 görsel hazır (2 bölüm)"), imagesRun.getLog());
        var tts = id(project, StepType.VOICE);
        when(agent.generateTts(eq("A."), anyString(), anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("first"));
        when(agent.generateTts(eq("B."), anyString(), anyString(), anyString(), eq(2), isNull()))
                .thenThrow(new AgentException()).thenReturn(new AgentGateway.Media("second"));
        assertEquals(StepStatus.FAILED, pipeline.runStep(tts).getStatus());
        var first = parts.getParts(project.getId()).getFirst();
        assertEquals("first", first.getAudioFile());
        when(agent.generateTts(eq("A."), anyString(), anyString(), anyString(), eq(1), eq("first"))).thenReturn(new AgentGateway.Media("first"));
        assertEquals(StepStatus.DONE, pipeline.runStep(tts).getStatus());
        // Tek görselin komutu değişti: sadece o görsel silinir, ses kalır
        var image = parts.imagesOf(first.getId()).get(2);
        parts.updateImagePrompt(image.getId(), "new");
        assertEquals("first", parts.getParts(project.getId()).getFirst().getAudioFile());
        assertNull(parts.imagesOf(first.getId()).get(2).getFile());
        assertEquals("pic", parts.imagesOf(first.getId()).get(1).getFile());
        assertEquals("pic", media.regenerateImage(image.getId()).getFile());
        // Metin değişti: ses silinir, elle yazılan görsel komutu ve dosyası kalır
        var edited = parts.updatePart(first.getId(), "Changed.");
        assertNull(edited.getAudioFile());
        assertEquals("pic", parts.imagesOf(first.getId()).get(2).getFile());
        assertEquals(StepStatus.PENDING, state.getStep(tts).getStatus());
        when(agent.splitScript("A. B.", "LONG")).thenReturn(new AgentGateway.Split(List.of(""), 1, "auto"));
        assertEquals(StepStatus.FAILED, pipeline.runStep(splitId).getStatus());
        assertEquals("Changed.", parts.getParts(project.getId()).getFirst().getText());
    }

    @Autowired MusicService music;

    @Test void voicePlansTensionCuesPausesThereAndRenderGetsTheirTimes() {
        var project = project();
        state.saveScript(id(project, StepType.SCRIPT), "A. B. C. D.");
        when(agent.splitScript("A. B. C. D.", "LONG")).thenReturn(new AgentGateway.Split(List.of("A. B.", "C. D."), 2, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.SPLIT)).getStatus());
        when(agent.planCues(eq("Test"), eq(List.of("A. B.", "C. D.")), eq("LONG"), endsWith("/assets/library/sfx"), any(), eq(false)))
                .thenReturn(new AgentGateway.CuePlan(List.of(List.of(new AgentGateway.CueSpot(1, "impact")), List.of()), 1.6, null));
        when(agent.speakWithPauses(eq("A. B."), anyString(), anyString(), anyString(), eq(1), isNull(), eq(List.of(1)), eq(1.6)))
                .thenReturn(new AgentGateway.Speech("a1.wav", List.of(2.5)));
        when(agent.generateTts(eq("C. D."), anyString(), anyString(), anyString(), eq(2), isNull())).thenReturn(new AgentGateway.Media("a2.wav"));
        var voice = pipeline.runStep(id(project, StepType.VOICE));
        assertEquals(StepStatus.DONE, voice.getStatus(), voice.getLog());
        assertTrue(voice.getLog().contains("Gerilim anı: 1 (impact)"), voice.getLog());

        // Yeniden çalışınca plan tekrar yapılmaz; sesler önbellekten, zamanlar korunur
        when(agent.speakWithPauses(eq("A. B."), anyString(), anyString(), anyString(), eq(1), eq("a1.wav"), eq(List.of(1)), eq(1.6)))
                .thenReturn(new AgentGateway.Speech("a1.wav", List.of()));
        when(agent.generateTts(eq("C. D."), anyString(), anyString(), anyString(), eq(2), eq("a2.wav"))).thenReturn(new AgentGateway.Media("a2.wav"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.VOICE)).getStatus());
        verify(agent, times(1)).planCues(any(), any(), any(), any(), any(), anyBoolean());

        // Kurgu: anın zamanı, türü, duraklaması ve kütüphane yolu gider
        when(agent.generateImagePrompts("Test", List.of("A. B.", "C. D."), "LONG", ScriptPartService.IMAGES_PER_PART, profile(), false))
                .thenReturn(new AgentGateway.Prompts(prompts("one", "two"), null));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.VISUAL_PROMPTS)).getStatus());
        when(agent.generateImage(anyString(), anyString(), anyInt(), isNull(), eq("LONG"), anyInt(), any()))
                .thenReturn(new AgentGateway.Media("pic"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.IMAGES)).getStatus());
        music.select(project.getId(), MusicService.NONE);
        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("v.mp4", 30.0, 10, 10, "libx264", null, false,
                0, null, null, null, 0, 1));
        var render = pipeline.runStep(id(project, StepType.RENDER));
        assertEquals(StepStatus.DONE, render.getStatus(), render.getLog());
        assertTrue(render.getLog().contains("Gerilim anı: 1"), render.getLog());
        verify(agent).render(argThat(job -> job.parts().get(0).cues().equals(List.of(new AgentGateway.RenderCue(2.5, "impact", 1.6)))
                && job.parts().get(1).cues().isEmpty() && job.cueSfxDir().endsWith("/assets/library/sfx")));

        // Metin düzenlenince o bölümün anı düşer (cümleler değişti): düz seslendirilir, yeniden planlanmaz
        var first = parts.getParts(project.getId()).getFirst();
        parts.updatePart(first.getId(), "A changed. B.");
        when(agent.generateTts(eq("A changed. B."), anyString(), anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("a1b.wav"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.VOICE)).getStatus());
        verify(agent, times(1)).planCues(any(), any(), any(), any(), any(), anyBoolean());
        assertEquals("a1b.wav", parts.getParts(project.getId()).getFirst().getAudioFile());
    }

    @Test void voiceStillRunsWhenCuePlanningFails() {
        var project = project();
        splitOne(project, "A. B. C.");
        when(agent.planCues(any(), any(), any(), any(), any(), anyBoolean())).thenThrow(new AgentException());
        when(agent.generateTts(eq("A. B. C."), anyString(), anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("a.wav"));
        var voice = pipeline.runStep(id(project, StepType.VOICE));
        assertEquals(StepStatus.DONE, voice.getStatus(), voice.getLog());
        assertTrue(voice.getLog().contains("Gerilim anı: planlanamadı"), voice.getLog());
        verify(agent, never()).speakWithPauses(any(), any(), any(), any(), anyInt(), any(), any(), anyDouble());
    }

    @Autowired ChannelService channelService;

    @Test void voiceUsesTheChannelsEngineAndDefaultsToQwen() {
        var channel = channelRepository.findBySlug("curiosity-of-things").orElseThrow();
        var before = channel.getVoiceEngine();
        try {
            channel.setVoiceEngine(null);
            channelRepository.save(channel);
            var project = project();
            splitOne(project, "A. B. C.");
            when(agent.planCues(any(), any(), any(), any(), any(), anyBoolean()))
                    .thenReturn(new AgentGateway.CuePlan(List.of(List.of()), 1.6, null));
            when(agent.generateTts(eq("A. B. C."), anyString(), anyString(), anyString(), eq(1), any()))
                    .thenReturn(new AgentGateway.Media("a.wav"));
            var voice = pipeline.runStep(id(project, StepType.VOICE));
            assertEquals(StepStatus.DONE, voice.getStatus(), voice.getLog());
            assertTrue(voice.getLog().contains("Ses motoru: Qwen3-TTS"), voice.getLog());
            verify(agent).generateTts(eq("A. B. C."), anyString(), eq("QWEN"), anyString(), eq(1), isNull());

            // Kanal XTTS'e geçti: sonraki seslendirme XTTS ile istenir
            assertEquals(com.curiosity.agent_backend.domain.VoiceEngine.XTTS,
                    channelService.update(channel.getId(), null, null, "xtts", null, null).getVoiceEngine());
            assertThrows(PipelineInputException.class,
                    () -> channelService.update(channel.getId(), null, null, "piper", null, null));
            var again = pipeline.runStep(id(project, StepType.VOICE));
            assertTrue(again.getLog().contains("Ses motoru: XTTS v2"), again.getLog());
            verify(agent).generateTts(eq("A. B. C."), anyString(), eq("XTTS"), anyString(), eq(1), eq("a.wav"));
        } finally {
            var restored = channelRepository.findBySlug("curiosity-of-things").orElseThrow();
            restored.setVoiceEngine(before);
            channelRepository.save(restored);
        }
    }
}
