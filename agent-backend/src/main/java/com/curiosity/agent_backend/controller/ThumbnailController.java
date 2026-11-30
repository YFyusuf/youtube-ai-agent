package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.dto.ProjectDetailResponse;
import com.curiosity.agent_backend.service.OutputPaths;
import com.curiosity.agent_backend.service.ThumbnailService;
import com.curiosity.agent_backend.service.VideoProjectService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Kapak adaylarını göster ve birini seç. */
@RestController
@RequestMapping("/api/projects/{id}")
public class ThumbnailController {
    private final ThumbnailService thumbnails;
    private final VideoProjectService projects;
    private final OutputPaths paths;

    public ThumbnailController(ThumbnailService thumbnails, VideoProjectService projects, OutputPaths paths) {
        this.thumbnails = thumbnails;
        this.projects = projects;
        this.paths = paths;
    }

    @GetMapping("/thumbnails/{index}")
    public ResponseEntity<Resource> candidate(@PathVariable Long id, @PathVariable int index) {
        return thumbnails.candidate(id, index)
                .<ResponseEntity<Resource>>map(file -> ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
                        .body(new FileSystemResource(file)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record SelectThumbnailRequest(int index) {}

    @PutMapping("/thumbnail")
    public ProjectDetailResponse select(@PathVariable Long id, @RequestBody SelectThumbnailRequest request) {
        thumbnails.select(id, request.index());
        var project = projects.getProject(id);
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }
}
