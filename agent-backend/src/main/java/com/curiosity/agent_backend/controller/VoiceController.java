package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.service.PipelineInputException;
import com.curiosity.agent_backend.service.VoiceService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.io.UncheckedIOException;
import java.util.List;

/** Referans sesler: liste, dinleme, WAV yükleme (sadece assets/voices). */
@RestController
@RequestMapping("/api/voices")
public class VoiceController {
    private static final MediaType WAV = MediaType.parseMediaType("audio/wav");

    private final VoiceService voices;

    public VoiceController(VoiceService voices) {
        this.voices = voices;
    }

    @GetMapping
    public List<VoiceService.Voice> list() {
        return voices.list();
    }

    @GetMapping("/{file}")
    public ResponseEntity<Resource> play(@PathVariable String file) {
        return voices.path(file).filter(Files::isRegularFile)
                .map(p -> ResponseEntity.ok().contentType(WAV).<Resource>body(new FileSystemResource(p)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public VoiceService.Voice upload(@RequestParam("file") MultipartFile file,
                                     @RequestParam(value = "name", required = false) String name) {
        if (file.isEmpty()) throw new PipelineInputException("Ses dosyası boş.");
        try (var in = file.getInputStream()) {
            return voices.upload(in, file.getOriginalFilename(), name, file.getSize());
        } catch (IOException ex) {
            throw new UncheckedIOException("Ses yüklenemedi", ex);
        }
    }
}
