package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.dto.ProjectDetailResponse;
import com.curiosity.agent_backend.dto.UpdateModeRequest;
import com.curiosity.agent_backend.service.OutputPaths;
import com.curiosity.agent_backend.service.PipelineRunner;
import com.curiosity.agent_backend.service.PipelineState;
import com.curiosity.agent_backend.service.VideoProjectService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * Pipeline motorunun kontrolü. Her uç noktası projenin güncel halini döner;
 * arayüz ilerlemeyi GET /api/projects/{id} ile periyodik sorarak izler.
 */
@RestController
@RequestMapping("/api/projects/{id}/pipeline")
public class PipelineController {
    private final PipelineRunner runner;
    private final PipelineState state;
    private final VideoProjectService projects;
    private final OutputPaths paths;

    public PipelineController(PipelineRunner runner, PipelineState state,
                              VideoProjectService projects, OutputPaths paths) {
        this.runner = runner;
        this.state = state;
        this.projects = projects;
        this.paths = paths;
    }

    /** Başlat; hata sonrası "yeniden dene" de bu. */
    @PostMapping("/start")
    public ProjectDetailResponse start(@PathVariable Long id) {
        runner.start(id);
        return detail(id);
    }

    /** Hibrit mod: onayla ve sıradaki adıma geç. */
    @PostMapping("/approve")
    public ProjectDetailResponse approve(@PathVariable Long id) {
        runner.approve(id);
        return detail(id);
    }

    /** Ücretli API'ye onay: bekleyen adım bir kez API ile çalışır. */
    @PostMapping("/approve-paid")
    public ProjectDetailResponse approvePaid(@PathVariable Long id) {
        runner.approvePaid(id);
        return detail(id);
    }

    @PostMapping("/stop")
    public ProjectDetailResponse stop(@PathVariable Long id) {
        runner.stop(id);
        return detail(id);
    }

    @PutMapping("/mode")
    public ProjectDetailResponse mode(@PathVariable Long id, @Valid @RequestBody UpdateModeRequest request) {
        state.setMode(id, request.mode());
        return detail(id);
    }

    private ProjectDetailResponse detail(Long id) {
        var project = projects.getProject(id);
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }
}
