package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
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
        if (runState(project) == RunState.ACTIVE)
            throw new PipelineConflict("Pipeline çalışıyor. Part düzenlemek için önce durdur.");
        boolean current = project.getCurrentSplit() != null ? project.getCurrentSplit()
                : project.getSteps().stream().anyMatch(s -> s.getType() == StepType.SPLIT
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

    /**
     * Adımı RUNNING yapar. Ön koşul adımları bitmemişse ya da motor çalışırken
     * elle çalıştırılmak istenirse reddeder. fromRunner: çağıran motor mu.
     */
    public PipelineStep start(Long id, boolean fromRunner) {
        var step = lockStep(id);
        var project = step.getProject();
        requireIdle(project);
        if (fromRunner && project.getRunState() != RunState.ACTIVE)
            throw new PipelineConflict("Pipeline durduruldu.");
        if (!fromRunner) {
            if (project.getRunState() == RunState.ACTIVE)
                throw new PipelineConflict("Pipeline çalışıyor. Elle adım çalıştırmak için önce durdur.");
            // Elle müdahale: bekleyen onay varsa iptal olur, kontrol kullanıcıda
            project.setRunState(RunState.IDLE);
        }
        requirePrerequisites(step);
        if (step.getType() == StepType.SPLIT && step.getProject().getCurrentSplit() == null)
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

    private static void requirePrerequisites(PipelineStep step) {
        for (var required : step.getType().requires()) {
            boolean ready = step.getProject().getSteps().stream()
                    .anyMatch(s -> s.getType() == required && isComplete(s.getStatus()));
            if (!ready) throw new PipelineConflict("Önce " + required + " adımı tamamlanmalı.");
        }
    }

    static boolean isComplete(StepStatus status) {
        return status == StepStatus.DONE || status == StepStatus.SKIPPED;
    }

    // ---- Motor (PipelineRunner) geçişleri ----

    /** Motoru başlatır; sadece izin verilen durumlardan geçilebilir. */
    public void beginRun(Long projectId, Set<RunState> allowedFrom) {
        var project = lock(projectId);
        var current = runState(project);
        if (!allowedFrom.contains(current))
            throw new PipelineConflict(switch (current) {
                case ACTIVE -> "Pipeline zaten çalışıyor.";
                case AWAITING_APPROVAL -> "Pipeline onay bekliyor.";
                case AWAITING_PAID_APPROVAL -> "Pipeline ücretli API onayı bekliyor.";
                case IDLE -> "Pipeline çalışmıyor.";
            });
        requireIdle(project);
        project.setRunState(RunState.ACTIVE);
        project.setStopRequested(false);
    }

    /** Sıradaki çalıştırılacak adım; durdurma istendiyse ya da iş bittiyse null (motor IDLE olur). */
    public Long nextStep(Long projectId) {
        var project = lock(projectId);
        if (runState(project) != RunState.ACTIVE) return null;
        var next = project.getSteps().stream()
                .filter(s -> !isComplete(s.getStatus()))
                .min(Comparator.comparingInt(PipelineStep::getOrderIndex));
        if (project.isStopRequested() || next.isEmpty()) {
            project.setRunState(RunState.IDLE);
            project.setStopRequested(false);
            return null;
        }
        return next.get().getId();
    }

    /** Adım bittikten sonra: devam edilecekse true. */
    public boolean afterStep(Long projectId, StepStatus finished) {
        var project = lock(projectId);
        if (runState(project) != RunState.ACTIVE) return false; // ör. ücretli onay bekliyor
        if (finished != StepStatus.DONE) {
            project.setRunState(RunState.IDLE);
            return false;
        }
        if (mode(project) == PipelineMode.HYBRID) {
            project.setRunState(project.isStopRequested() ? RunState.IDLE : RunState.AWAITING_APPROVAL);
            project.setStopRequested(false);
            return false;
        }
        return true;
    }

    /** Çalışıyorsa adım bitince durur; onay bekliyorsa hemen IDLE olur. */
    public VideoProject requestStop(Long projectId) {
        var project = lock(projectId);
        if (runState(project) == RunState.ACTIVE) project.setStopRequested(true);
        else project.setRunState(RunState.IDLE);
        return project;
    }

    /** Motor beklenmedik şekilde çökerse projeyi kilitli bırakmamak için. */
    public void abortRun(Long projectId) {
        var project = lock(projectId);
        project.setRunState(RunState.IDLE);
        project.setStopRequested(false);
    }

    public VideoProject setMode(Long projectId, PipelineMode mode) {
        var project = lock(projectId);
        project.setMode(mode);
        return project;
    }

    static RunState runState(VideoProject project) {
        return project.getRunState() == null ? RunState.IDLE : project.getRunState();
    }

    static PipelineMode mode(VideoProject project) {
        return project.getMode() == null ? PipelineMode.HYBRID : project.getMode();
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

    /** Tek iş başarısız ama dosyalar değişmedi (ör. klip reddedildi): adım eski durumuna döner, hata sayılmaz. */
    public void restorePart(PartRun run) {
        var step = lockStep(run.stepId());
        step.setStatus(run.previous());
        step.setLog(run.log());
        step.setStartedAt(run.started());
        step.setFinishedAt(run.finished());
        refresh(step.getProject());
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
        invalidateMediaDependents(step.getProject());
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
        // Abonelikler tükendi: kullanıcı ücretli API'ye onay verene kadar bekle
        if (result.paidApprovalNeeded()) step.getProject().setRunState(RunState.AWAITING_PAID_APPROVAL);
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
        if (step.getType() != StepType.SCRIPT || script == null || script.isBlank())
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
            invalidate(project, EnumSet.complementOf(EnumSet.of(StepType.SCRIPT)));
        }
    }

    static void invalidateAfterSplit(VideoProject project) {
        invalidate(project, EnumSet.complementOf(EnumSet.of(StepType.SCRIPT, StepType.SPLIT)));
    }

    // Ses ya da görsel değişince videodan sonraki her şey yeniden üretilmeli
    static void invalidateMediaDependents(VideoProject project) {
        invalidate(project, EnumSet.of(StepType.RENDER, StepType.METADATA, StepType.THUMBNAIL,
                StepType.PUBLISH, StepType.ARCHIVE));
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

    // Adım durumlarından projenin genel durumunu hesaplar
    public static void refresh(VideoProject project) {
        var states = project.getSteps().stream().map(PipelineStep::getStatus).toList();
        if (states.contains(StepStatus.RUNNING)) project.setOverallStatus(StepStatus.RUNNING);
        else if (states.contains(StepStatus.FAILED)) project.setOverallStatus(StepStatus.FAILED);
        else if (states.stream().allMatch(s -> s == StepStatus.DONE || s == StepStatus.SKIPPED))
            project.setOverallStatus(StepStatus.DONE);
        else project.setOverallStatus(StepStatus.PENDING);
    }
}
