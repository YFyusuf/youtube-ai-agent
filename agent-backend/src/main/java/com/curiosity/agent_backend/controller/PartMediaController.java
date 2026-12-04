package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.service.MediaService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.Optional;

/** Arayüzde dinlemek/görmek için bölüm sesini ve bölüm görsellerini verir. */
@RestController
@RequestMapping("/api/projects")
public class PartMediaController {
    private final MediaService media;

    public PartMediaController(MediaService media) {
        this.media = media;
    }

    @GetMapping("/parts/{partId}/audio")
    public ResponseEntity<Resource> audio(@PathVariable Long partId) {
        return serve(media.audioFile(partId));
    }

    @GetMapping("/part-images/{imageId}/file")
    public ResponseEntity<Resource> image(@PathVariable Long imageId) {
        return serve(media.imageFile(imageId));
    }

    @GetMapping("/part-images/{imageId}/video")
    public ResponseEntity<Resource> video(@PathVariable Long imageId) {
        return serve(media.videoFile(imageId));
    }

    private static ResponseEntity<Resource> serve(Optional<Path> file) {
        if (file.isEmpty()) return ResponseEntity.notFound().build();
        var resource = new FileSystemResource(file.get());
        var type = MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM);
        return ResponseEntity.ok().contentType(type).body(resource);
    }
}
