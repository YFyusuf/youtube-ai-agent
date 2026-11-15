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
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class PipelineIntegrationTest {
    @Autowired VideoProjectService projects;
    @Autowired PipelineService pipeline;
    @Autowired PipelineState state;
    @Autowired ScriptPartService parts;
    @Autowired MediaService media;
    @MockitoBean AgentGateway agent;
    @Autowired PipelineStepRepository steps;

    private ScriptPart splitOne(VideoProject project, String script) {
        state.saveScript(id(project, StepType.SCRIPT_GENERATE), script);
        when(agent.splitScript(script)).thenReturn(new AgentGateway.Split(List.of(script), 1, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.SCRIPT_SPLIT)).getStatus());
        return parts.getParts(project.getId()).getFirst();
    }

    @Test void changedScriptBlocksOldPartsUntilNewSplitSucceeds(@TempDir Path directory) throws Exception {
        var project = project();
        var old = splitOne(project, "Old.");
        var file = Files.writeString(directory.resolve("voice.wav"), "original");
        when(agent.generateTts(anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(file.toString()));
        media.regenerate(old.getId(), StepType.TTS_GENERATE);
        var completed = steps.findByProjectIdOrderByOrderIndexAsc(project.getId());
        completed.forEach(s -> s.setStatus(StepStatus.DONE));
        steps.saveAll(completed);

        state.saveScript(id(project, StepType.SCRIPT_GENERATE), "New.");
        for (var step : steps.findByProjectIdOrderByOrderIndexAsc(project.getId())) {
            assertEquals(step.getType() == StepType.SCRIPT_GENERATE ? StepStatus.DONE : StepStatus.PENDING,
                    step.getStatus(), step.getType().name());
        }
        when(agent.splitScript("New.")).thenReturn(new AgentGateway.Split(List.of(), 0, "auto"),
                new AgentGateway.Split(List.of("New."), 1, "auto"));
        var split = id(project, StepType.SCRIPT_SPLIT);
        assertEquals(StepStatus.FAILED, pipeline.runStep(split).getStatus());
        clearInvocations(agent);
        assertTrue(parts.getParts(project.getId()).isEmpty());
        for (var type : List.of(StepType.TTS_GENERATE, StepType.IMAGE_PROMPT, StepType.IMAGE_GENERATE))
            assertEquals(StepStatus.FAILED, pipeline.runStep(id(project, type)).getStatus());
        assertThrows(PipelineConflict.class, () -> parts.updatePart(old.getId(), "Wrong.", null));
        assertThrows(PipelineConflict.class, () -> media.regenerate(old.getId(), StepType.TTS_GENERATE));
        verifyNoInteractions(agent);
        assertEquals(StepStatus.DONE, pipeline.runStep(split).getStatus());
        var current = parts.getParts(project.getId()).getFirst();
        assertEquals("New.", current.getText());
        assertNull(current.getAudioFile());
        assertEquals("original", Files.readString(file));
    }

    @Test void echoedGeneratedPromptExpiresButExplicitManualPromptSurvivesTextChanges() {
        var project = project();
        var part = splitOne(project, "First.");
        parts.applyPrompts(project.getId(), List.of("auto"));
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("pic"));
        when(agent.generateTts(anyString(), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("voice"));
        media.regenerate(part.getId(), StepType.IMAGE_GENERATE);
        media.regenerate(part.getId(), StepType.TTS_GENERATE);
        var changed = parts.updatePart(part.getId(), "Second.", "auto");
        assertNull(changed.getImagePrompt());
        assertNull(changed.getImageFile());
        assertNull(changed.getAudioFile());
        parts.updatePart(part.getId(), "Second.", "manual");
        media.regenerate(part.getId(), StepType.IMAGE_GENERATE);
        clearInvocations(agent);
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.IMAGE_PROMPT)).getStatus());
        verifyNoInteractions(agent);
        parts.applyPrompts(project.getId(), List.of("replacement"));
        var retained = parts.updatePart(part.getId(), "Third.", "manual");
        assertEquals("manual", retained.getImagePrompt());
        assertEquals("pic", retained.getImageFile());
    }

    @Test void failedRegenerationNeverRestoresDoneOrDiscardsPriorFile(@TempDir Path directory) throws Exception {
        var project = project();
        var part = splitOne(project, "First.");
        parts.applyPrompts(project.getId(), List.of("scene"));
        var audio = Files.writeString(directory.resolve("audio.wav"), "original");
        var image = directory.resolve("missing.jpg");
        when(agent.generateTts(anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(audio.toString())).thenThrow(new AgentException());
        when(agent.generateImage(anyString(), anyString(), eq(1), isNull()))
                .thenReturn(new AgentGateway.Media(image.toString()), new AgentGateway.Media(""));
        for (var type : List.of(StepType.TTS_GENERATE, StepType.IMAGE_GENERATE)) {
            var step = id(project, type);
            assertEquals(StepStatus.DONE, pipeline.runStep(step).getStatus());
            assertThrows(AgentException.class, () -> media.regenerate(part.getId(), type));
            var failed = state.getStep(step);
            assertEquals(StepStatus.FAILED, failed.getStatus());
            assertNotNull(failed.getFinishedAt());
        }
        var retained = parts.getParts(project.getId()).getFirst();
        assertEquals(audio.toString(), retained.getAudioFile());
        assertEquals("original", Files.readString(audio));
        assertEquals(StepStatus.FAILED, projects.getProject(project.getId()).getOverallStatus());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void unexpectedFailureIsTraceableWithoutPersistingOrLoggingItsMessage(CapturedOutput output) {
        var project = project();
        var step = id(project, StepType.SCRIPT_GENERATE);
        when(agent.generateScript("Test")).thenThrow(new IllegalArgumentException("PRIVATE-SENTINEL"));
        var failed = pipeline.runStep(step);
        assertEquals(StepStatus.FAILED, failed.getStatus());
        assertFalse(failed.getLog().contains("PRIVATE-SENTINEL"));
        assertTrue(output.getAll().contains("project=" + project.getId() + " step=" + step));
        assertTrue(output.getAll().contains("exception=java.lang.IllegalArgumentException"));
        assertFalse(output.getAll().contains("PRIVATE-SENTINEL"));
    }


    private VideoProject project() {
        return projects.createProject("Test", UUID.randomUUID().toString());
    }

    private Long id(VideoProject project, StepType type) {
        return project.getSteps().stream().filter(s -> s.getType() == type).findFirst().orElseThrow().getId();
    }

    @Test void rejectDuplicateAndUnsupportedStep() {
        var project = project();
        assertThrows(PipelineConflict.class, () -> projects.createProject("Other", project.getFolderName().toUpperCase()));
        assertThrows(PipelineConflict.class, () -> projects.updateFolderName(project().getId(), project.getFolderName()));
        assertEquals(StepStatus.FAILED, pipeline.runStep(id(project, StepType.UPLOAD)).getStatus());
        assertEquals(StepStatus.FAILED, projects.getProject(project.getId()).getOverallStatus());
        verifyNoInteractions(agent);
    }

    @Test void failedValidationKeepsEditableDraftAndManualSaveInvalidatesPriorReview() {
        var project = project();
        var generate = id(project, StepType.SCRIPT_GENERATE);
        when(agent.generateScript("Test")).thenReturn(new AgentGateway.Script(
                "Test", "Draft.", false, 3, List.of("too short"), null));
        assertEquals(StepStatus.FAILED, pipeline.runStep(generate).getStatus());
        assertEquals("Draft.", projects.getProject(project.getId()).getRawScript());
        when(agent.reviewScript("Test", "Draft.")).thenReturn(new AgentGateway.Review(true, "OK", List.of(), List.of()));
        var review = id(project, StepType.SCRIPT_REVIEW);
        assertEquals(StepStatus.DONE, pipeline.runStep(review).getStatus());
        assertEquals(StepStatus.DONE, state.saveScript(generate, "Edited draft.").getStatus());
        assertEquals(StepStatus.PENDING, state.getStep(review).getStatus());
    }

    @Test void sameStepCannotRunTwiceWhileAgentIsBusy() throws Exception {
        var project = project();
        Long id = id(project, StepType.SCRIPT_GENERATE);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(agent.generateScript("Test")).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            entered.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return new AgentGateway.Script("Test", "Hello.", true, 1, List.of(), null);
        });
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
            verify(agent).generateScript("Test");
        }
    }

    @Test void partialMediaFailureCanRetryAndManualEditsInvalidateOnlyAffectedOutputs() {
        var project = project();
        var splitId = id(project, StepType.SCRIPT_SPLIT);
        assertEquals(StepStatus.FAILED, pipeline.runStep(splitId).getStatus());
        state.saveScript(id(project, StepType.SCRIPT_GENERATE), "A. B.");
        when(agent.reviewScript("Test", "A. B.")).thenReturn(new AgentGateway.Review(true, "OK", List.of(), List.of()));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.SCRIPT_REVIEW)).getStatus());
        when(agent.splitScript("A. B.")).thenReturn(new AgentGateway.Split(List.of("A.", "B."), 2, "auto"));
        assertEquals(StepStatus.DONE, pipeline.runStep(splitId).getStatus());
        when(agent.generateImagePrompts("Test", List.of("A.", "B.")))
                .thenReturn(new AgentGateway.Prompts(List.of("one", "two")));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.IMAGE_PROMPT)).getStatus());
        when(agent.generateImage(anyString(), anyString(), anyInt(), isNull())).thenReturn(new AgentGateway.Media("pic"));
        assertEquals(StepStatus.DONE, pipeline.runStep(id(project, StepType.IMAGE_GENERATE)).getStatus());
        var tts = id(project, StepType.TTS_GENERATE);
        when(agent.generateTts(eq("A."), anyString(), eq(1), isNull())).thenReturn(new AgentGateway.Media("first"));
        when(agent.generateTts(eq("B."), anyString(), eq(2), isNull()))
                .thenThrow(new AgentException()).thenReturn(new AgentGateway.Media("second"));
        assertEquals(StepStatus.FAILED, pipeline.runStep(tts).getStatus());
        var first = parts.getParts(project.getId()).getFirst();
        assertEquals("first", first.getAudioFile());
        when(agent.generateTts(eq("A."), anyString(), eq(1), eq("first"))).thenReturn(new AgentGateway.Media("first"));
        assertEquals(StepStatus.DONE, pipeline.runStep(tts).getStatus());
        assertEquals("first", parts.updatePart(first.getId(), "A.", "new").getAudioFile());
        assertNull(parts.getParts(project.getId()).getFirst().getImageFile());
        assertEquals("pic", media.regenerate(first.getId(), StepType.IMAGE_GENERATE).getImageFile());
        var edited = parts.updatePart(first.getId(), "Changed.", "new");
        assertNull(edited.getAudioFile());
        assertEquals("pic", edited.getImageFile());
        assertEquals(StepStatus.PENDING, state.getStep(tts).getStatus());
        when(agent.splitScript("A. B.")).thenReturn(new AgentGateway.Split(List.of(""), 1, "auto"));
        assertEquals(StepStatus.FAILED, pipeline.runStep(splitId).getStatus());
        assertEquals("Changed.", parts.getParts(project.getId()).getFirst().getText());
    }
}
