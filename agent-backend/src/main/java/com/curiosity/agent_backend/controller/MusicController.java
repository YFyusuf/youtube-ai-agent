package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.dto.ProjectDetailResponse;
import com.curiosity.agent_backend.service.MusicService;
import com.curiosity.agent_backend.service.OutputPaths;
import com.curiosity.agent_backend.service.VideoProjectService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Fon müziği: kütüphaneden öneriler, dinleme, seçim (seçilmeden kurgu bekler). */
@RestController
@RequestMapping("/api")
public class MusicController {
    private final MusicService music;
    private final VideoProjectService projects;
    private final OutputPaths paths;

    public MusicController(MusicService music, VideoProjectService projects, OutputPaths paths) {
        this.music = music;
        this.projects = projects;
        this.paths = paths;
    }

    @GetMapping("/projects/{id}/music")
    public MusicService.Options options(@PathVariable Long id) {
        return music.options(id);
    }

    public record SelectMusicRequest(String choice) {}

    @PutMapping("/projects/{id}/music")
    public ProjectDetailResponse select(@PathVariable Long id, @RequestBody SelectMusicRequest request) {
        music.select(id, request.choice());
        var project = projects.getProject(id);
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }

    @GetMapping("/music/library/{name}")
    public ResponseEntity<Resource> listen(@PathVariable String name) {
        return music.file(name)
                .<ResponseEntity<Resource>>map(file -> ResponseEntity.ok()
                        .contentType(MediaTypeFactory.getMediaType(file.getFileName().toString())
                                .orElse(MediaType.APPLICATION_OCTET_STREAM))
                        .body(new FileSystemResource(file)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
