package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.service.LegacyArchiveService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Galeride sisteme gelmeden önceki arşiv videoları (sadece okuma). */
@RestController
@RequestMapping("/api/archive/legacy")
public class LegacyArchiveController {
    private final LegacyArchiveService legacy;

    public LegacyArchiveController(LegacyArchiveService legacy) {
        this.legacy = legacy;
    }

    @GetMapping
    public List<LegacyArchiveService.LegacyVideo> list() {
        return legacy.list();
    }

    /** kind: video | thumbnail. id: arşiv köküne göre klasör yolu. */
    @GetMapping("/file")
    public ResponseEntity<Resource> file(@RequestParam String id, @RequestParam String kind) {
        return legacy.file(id, kind)
                .<ResponseEntity<Resource>>map(path -> {
                    var resource = new FileSystemResource(path);
                    var type = MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM);
                    return ResponseEntity.ok().contentType(type).body(resource);
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
