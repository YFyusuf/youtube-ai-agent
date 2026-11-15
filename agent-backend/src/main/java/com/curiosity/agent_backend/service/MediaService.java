package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.*;
import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import static com.curiosity.agent_backend.service.PipelineStepHandler.Result;

@Service
public class MediaService {
    private static final Logger log = LoggerFactory.getLogger(MediaService.class);
    private final AgentGateway agent;
    private final OutputPaths paths;
    private final ScriptPartRepository parts;
    private final PipelineState state;

    public MediaService(AgentGateway agent, OutputPaths paths, ScriptPartRepository parts, PipelineState state) {
        this.agent = agent;
        this.paths = paths;
        this.parts = parts;
        this.state = state;
    }

    Result generate(VideoProject project, StepType type) {
        var batch = parts.findCurrentParts(project.getId());
        if (batch.isEmpty()) return Result.failed("Part yok. Önce SCRIPT_SPLIT çalıştırılmalı.");
        String directory = directory(project, type);
        batch.forEach(part -> validate(part, type));
        int ready = 0;
        for (var part : batch) {
            String file = type == StepType.TTS_GENERATE ? part.getAudioFile() : part.getImageFile();
            try {
                write(part, directory, type, file);
                ready++;
            } catch (AgentException ex) {
                return Result.failed("Part " + part.getOrderIndex() + ": " + ex.getMessage()
                        + " Hazır part: " + ready + ".");
            }
        }
        return Result.done(ready + " part için dosyalar hazır.");
    }

    public ScriptPart regenerate(Long id, StepType type) {
        var run = state.startPart(id, type);
        ScriptPart updated;
        try {
            var part = parts.findWithProjectById(id).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
            validate(part, type);
            updated = write(part, directory(part.getProject(), type), type, null);
        } catch (RuntimeException | Error failure) {
            try {
                state.releasePart(run, false);
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
                log.error("Part release failed part={} step={} exception={}",
                        id, run.stepId(), cleanupFailure.getClass().getName());
            }
            log.warn("Part regeneration failed part={} type={} exception={}", id, type, failure.getClass().getName());
            throw failure;
        }
        state.releasePart(run, true);
        return updated;
    }

    private String directory(VideoProject project, StepType type) {
        return paths.directory(project, type == StepType.TTS_GENERATE ? "ses" : "gorseller");
    }

    private void validate(ScriptPart part, StepType type) {
        if (type == StepType.TTS_GENERATE) ScriptPartService.validateText(part.getText());
        else if (part.getImagePrompt() == null || part.getImagePrompt().isBlank())
            throw new PipelineInputException("Görsel prompt eksik. Önce IMAGE_PROMPT çalıştırılmalı.");
    }

    private ScriptPart write(ScriptPart part, String directory, StepType type, String cachedFile) {
        var result = type == StepType.TTS_GENERATE
                ? agent.generateTts(part.getText(), directory, part.getOrderIndex(), cachedFile)
                : agent.generateImage(part.getImagePrompt(), directory, part.getOrderIndex(), cachedFile);
        if (result == null || result.file() == null || result.file().isBlank()) throw new AgentException();
        if (result.file().equals(cachedFile)) return part;
        if (type == StepType.TTS_GENERATE) part.setAudioFile(result.file());
        else part.setImageFile(result.file());
        return parts.save(part);
    }
}
