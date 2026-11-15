package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.Objects;

@Service
@Transactional
public class PipelineState {
    private final VideoProjectRepository projects;
    private final PipelineStepRepository steps;
    private final ScriptPartRepository parts;

    public PipelineState(VideoProjectRepository projects, PipelineStepRepository steps, ScriptPartRepository parts) {
        this.projects = projects;
        this.steps = steps;
        this.parts = parts;
    }

    private VideoProject lock(Long projectId) {
        return projects.lockById(projectId).orElseThrow(() -> new PipelineInputException("Proje bulunamadı."));
    }

    public VideoProject lockPartProject(Long partId) {
        var project = lock(parts.projectId(partId).orElseThrow(() -> new PipelineInputException("Part bulunamadı.")));
        requireIdle(project);
        boolean current = project.getCurrentSplit() != null ? project.getCurrentSplit()
                : project.getSteps().stream().anyMatch(s -> s.getType() == StepType.SCRIPT_SPLIT
                        && s.getStatus() == StepStatus.DONE);
        if (!current)
            throw new PipelineConflict("Önce güncel senaryo başarıyla bölünmeli.");
        return project;
    }

    private PipelineStep lockStep(Long id) {
        var project = lock(steps.projectId(id).orElseThrow(() -> new PipelineInputException("Adım bulunamadı.")));
        return project.getSteps().stream().filter(step -> id.equals(step.getId())).findFirst().orElseThrow();
    }

    static void requireIdle(VideoProject project) {
        if (project.getSteps().stream().anyMatch(step -> step.getStatus() == StepStatus.RUNNING))
            throw new PipelineConflict("Bu projede bir işlem zaten çalışıyor.");
    }

    public PipelineStep start(Long id) {
        var step = lockStep(id);
        requireIdle(step.getProject());
        if (step.getType() == StepType.SCRIPT_SPLIT && step.getProject().getCurrentSplit() == null)
            step.getProject().setCurrentSplit(step.getStatus() == StepStatus.DONE);
        start(step);
        return step;
    }

    private void start(PipelineStep step) {
        step.setStartedAt(Instant.now());
        step.setFinishedAt(null);
        step.setLog(null);
        step.setStatus(StepStatus.RUNNING);
        step.getProject().setOverallStatus(StepStatus.RUNNING);
    }

    // A single part run reserves its media step without declaring the whole batch complete.
    record PartRun(Long stepId, StepStatus previous, String log, Instant started, Instant finished) {}

    public PartRun startPart(Long partId, StepType type) {
        var project = lockPartProject(partId);
        var step = project.getSteps().stream().filter(s -> s.getType() == type).findFirst().orElseThrow();
        var previous = new PartRun(step.getId(), step.getStatus(), step.getLog(), step.getStartedAt(), step.getFinishedAt());
        start(step);
        return previous;
    }

    public void releasePart(PartRun run, boolean succeeded) {
        var step = lockStep(run.stepId());
        if (!succeeded) {
            step.setStatus(StepStatus.FAILED);
            step.setLog("Tek part yeniden üretilemedi. Önceki dosya kayıtları korundu.");
            step.setFinishedAt(Instant.now());
            refresh(step.getProject());
            return;
        }
        invalidateMediaDependents(step.getProject(), step.getType());
        step.setStatus(run.previous());
        step.setLog(run.log());
        step.setStartedAt(run.started());
        step.setFinishedAt(run.finished());
        refresh(step.getProject());
    }

    public PipelineStep finish(Long id, PipelineStepHandler.Result result) {
        var step = lockStep(id);
        if (step.getStatus() != StepStatus.RUNNING) throw new PipelineConflict("Adım çalışmıyor.");
        step.setStatus(result.status());
        step.setLog(result.log());
        step.setFinishedAt(Instant.now());
        refresh(step.getProject());
        return step;
    }

    @Transactional(readOnly = true)
    public PipelineStep getStep(Long id) {
        return steps.findWithProjectById(id).orElseThrow(() -> new PipelineInputException("Adım bulunamadı."));
    }

    public PipelineStep saveScript(Long id, String script) {
        var step = lockStep(id);
        requireIdle(step.getProject());
        if (step.getType() != StepType.SCRIPT_GENERATE || script == null || script.isBlank())
            throw new PipelineInputException("Senaryo veya adım geçersiz.");
        changeScript(step.getProject(), script);
        step.setStatus(StepStatus.DONE);
        step.setLog("Senaryo elle girildi (" + script.length() + " karakter).");
        step.setStartedAt(Instant.now());
        step.setFinishedAt(step.getStartedAt());
        refresh(step.getProject());
        return step;
    }

    public void storeGeneratedScript(Long projectId, String script) {
        changeScript(lock(projectId), script);
    }

    private void changeScript(VideoProject project, String script) {
        if (!Objects.equals(project.getRawScript(), script)) {
            project.setRawScript(script);
            project.setFinalScript(null);
            project.setCurrentSplit(false);
            invalidate(project, EnumSet.complementOf(EnumSet.of(StepType.SCRIPT_GENERATE)));
        }
    }

    static void invalidateAfterSplit(VideoProject project) {
        invalidate(project, EnumSet.complementOf(EnumSet.of(
                StepType.SCRIPT_GENERATE, StepType.SCRIPT_REVIEW, StepType.SCRIPT_SPLIT)));
    }

    static void invalidateMediaDependents(VideoProject project, StepType media) {
        var downstream = EnumSet.of(StepType.EDIT, StepType.THUMBNAIL, StepType.METADATA, StepType.UPLOAD);
        downstream.add(media == StepType.TTS_GENERATE ? StepType.TTS_QC : StepType.IMAGE_QC);
        invalidate(project, downstream);
    }

    static void invalidate(VideoProject project, Set<StepType> types) {
        for (var step : project.getSteps()) {
            if (types.contains(step.getType())) {
                step.setStatus(StepStatus.PENDING);
                step.setLog(null);
                step.setStartedAt(null);
                step.setFinishedAt(null);
            }
        }
        refresh(project);
    }

    static void refresh(VideoProject project) {
        var states = project.getSteps().stream().map(PipelineStep::getStatus).toList();
        if (states.contains(StepStatus.RUNNING)) project.setOverallStatus(StepStatus.RUNNING);
        else if (states.contains(StepStatus.FAILED)) project.setOverallStatus(StepStatus.FAILED);
        else if (states.stream().allMatch(s -> s == StepStatus.DONE || s == StepStatus.SKIPPED))
            project.setOverallStatus(StepStatus.DONE);
        else project.setOverallStatus(StepStatus.PENDING);
    }
}
