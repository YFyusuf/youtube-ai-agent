package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.ScriptPartRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

@Service
public class ScriptPartService {
    private final ScriptPartRepository parts;
    private final PipelineState state;
    private final VideoProjectRepository projects;

    public ScriptPartService(ScriptPartRepository parts, PipelineState state,
                             VideoProjectRepository projects) {
        this.parts = parts;
        this.state = state;
        this.projects = projects;
    }

    public List<ScriptPart> getParts(Long projectId) {
        return parts.findCurrentParts(projectId);
    }

    static void validateText(String text) {
        if (text == null || text.isBlank()) throw new PipelineInputException("Part metni boş olamaz.");
        for (String sentence : text.trim().split("(?<=[.!?])\\s+")) {
            if (sentence.length() > 250) throw new PipelineInputException("Cümle uzunluğu 250 karakteri aşıyor.");
        }
    }

    @Transactional
    public ScriptPart updatePart(Long id, String text, String prompt) {
        var project = state.lockPartProject(id);
        var part = parts.findById(id).orElseThrow(() -> new PipelineInputException("Part bulunamadı."));
        validateText(text);
        String requested = prompt == null || prompt.isBlank() ? null : prompt.trim();
        boolean promptEdited = !Objects.equals(requested, part.getImagePrompt());
        boolean textChanged = !Objects.equals(part.getText(), text.trim());
        boolean discardPrompt = textChanged && !promptEdited && !Boolean.TRUE.equals(part.getManualImagePrompt());
        if (textChanged) {
            part.setText(text.trim());
            part.setAudioFile(null);
            PipelineState.invalidate(project, EnumSet.of(StepType.TTS_GENERATE));
            PipelineState.invalidateMediaDependents(project, StepType.TTS_GENERATE);
        }
        if (promptEdited || discardPrompt) {
            part.setImagePrompt(discardPrompt ? null : requested);
            part.setManualImagePrompt(promptEdited && requested != null);
            part.setImageFile(null);
            var affected = EnumSet.of(StepType.IMAGE_GENERATE);
            if (part.getImagePrompt() == null) affected.add(StepType.IMAGE_PROMPT);
            PipelineState.invalidate(project, affected);
            PipelineState.invalidateMediaDependents(project, StepType.IMAGE_GENERATE);
        }
        return part;
    }

    private boolean setPrompt(ScriptPart part, String prompt) {
        String value = prompt == null || prompt.isBlank() ? null : prompt.trim();
        if (Objects.equals(value, part.getImagePrompt())) return false;
        part.setImagePrompt(value);
        part.setImageFile(null);
        return true;
    }

    @Transactional
    public void replaceParts(VideoProject project, List<String> texts) {
        if (texts == null || texts.isEmpty() || texts.stream().anyMatch(t -> t == null || t.isBlank()))
            throw new PipelineInputException("Agent geçerli part döndürmedi.");
        var managed = projects.getReferenceById(project.getId());
        parts.deleteAll(parts.findByProjectIdOrderByOrderIndexAsc(project.getId()));
        int index = 1;
        for (String text : texts) {
            var part = new ScriptPart();
            part.setProject(managed);
            part.setOrderIndex(index++);
            part.setText(text);
            parts.save(part);
        }
        managed.setCurrentSplit(true);
        PipelineState.invalidateAfterSplit(managed);
    }

    @Transactional
    public void applyPrompts(Long projectId, List<String> prompts) {
        var current = getParts(projectId);
        if (prompts == null || prompts.size() != current.size() ||
                prompts.stream().anyMatch(p -> p == null || p.isBlank()))
            throw new PipelineInputException("Agent her part için geçerli bir prompt döndürmedi.");
        boolean changed = false;
        for (int i = 0; i < current.size(); i++) {
            var part = current.get(i);
            if (Boolean.TRUE.equals(part.getManualImagePrompt())) continue;
            changed |= setPrompt(part, prompts.get(i));
            part.setManualImagePrompt(false);
        }
        if (changed) {
            var project = current.getFirst().getProject();
            PipelineState.invalidate(project, EnumSet.of(StepType.IMAGE_GENERATE));
            PipelineState.invalidateMediaDependents(project, StepType.IMAGE_GENERATE);
        }
    }
}
