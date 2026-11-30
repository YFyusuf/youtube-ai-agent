package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.dto.ProjectDetailResponse;
import com.curiosity.agent_backend.service.OutputPaths;
import com.curiosity.agent_backend.service.PublicationService;
import com.curiosity.agent_backend.service.VideoProjectService;
import com.curiosity.agent_backend.service.MediaService;
import com.curiosity.agent_backend.service.ScriptPartService;
import com.curiosity.agent_backend.service.StockService;
import com.curiosity.agent_backend.service.PipelineRunner;
import com.curiosity.agent_backend.service.PipelineConflict;
import org.springframework.http.MediaTypeFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;

/** Yayın paketi: final video/kapak (izle ya da indir) ve yayın linkinin kaydı. */
@RestController
@RequestMapping("/api/projects/{id}")
public class ProjectVideoController {
    private final VideoProjectService projects;
    private final OutputPaths paths;
    private final PublicationService publication;
    private final ScriptPartService parts;
    private final MediaService media;
    private final StockService stock;
    private final PipelineRunner runner;

    public ProjectVideoController(VideoProjectService projects, OutputPaths paths, PublicationService publication,
                                  ScriptPartService parts, MediaService media, StockService stock,
                                  PipelineRunner runner) {
        this.projects = projects;
        this.paths = paths;
        this.publication = publication;
        this.parts = parts;
        this.media = media;
        this.stock = stock;
        this.runner = runner;
    }

    /** Galeri kartı görseli: seçili kapak; yoksa ilk part'ın görseli; o da yoksa 404. */
    @GetMapping("/cover")
    public ResponseEntity<Resource> cover(@PathVariable Long id) {
        var thumbnail = Path.of(paths.finalThumbnail(projects.getProject(id)));
        if (Files.isRegularFile(thumbnail)) return serve(thumbnail, MediaType.IMAGE_JPEG, null);
        var current = parts.getParts(id);
        var firstImage = parts.imagesByPart(current).values().stream().flatMap(java.util.List::stream)
                .filter(i -> i.getFile() != null).findFirst()
                .flatMap(i -> media.imageFile(i.getId()));
        return firstImage.map(file -> serve(file, MediaTypeFactory.getMediaType(file.getFileName().toString())
                        .orElse(MediaType.IMAGE_JPEG), null))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Range desteğiyle ileri/geri sarılabilir; download=true ise dosya olarak iner. */
    @GetMapping("/video")
    public ResponseEntity<Resource> video(@PathVariable Long id, @RequestParam(defaultValue = "false") boolean download) {
        var project = projects.getProject(id);
        return serve(Path.of(paths.finalVideo(project)), MediaType.parseMediaType("video/mp4"),
                download ? project.getFolderName() + ".mp4" : null);
    }

    @GetMapping("/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable Long id, @RequestParam(defaultValue = "false") boolean download) {
        var project = projects.getProject(id);
        return serve(Path.of(paths.finalThumbnail(project)), MediaType.IMAGE_JPEG,
                download ? project.getFolderName() + "-thumbnail.jpg" : null);
    }

    public record PublicationRequest(String youtubeUrl, String instagramUrl) {}

    /** Kullanıcı videoyu yükledi: linki kaydet, Yayın adımını bitir. */
    @PutMapping("/publication")
    public ProjectDetailResponse publish(@PathVariable Long id, @RequestBody PublicationRequest request) {
        publication.markPublished(id, request.youtubeUrl(), request.instagramUrl());
        VideoProject project = projects.getProject(id);
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }

    /**
     * Şimdi paylaşmayacağım: paketi Drive'daki stok klasörüne kopyala, Yayın adımını bitir
     * ve motoru arşive devam ettir (yerel dosyalar doğrulanmış arşivden sonra silinir).
     */
    @PostMapping("/stock")
    public ProjectDetailResponse addToStock(@PathVariable Long id) {
        stock.addToStock(id);
        try {
            runner.start(id);
        } catch (PipelineConflict ignored) {
            // motor zaten çalışıyor/onay bekliyor: arşiv kullanıcı devam deyince çalışır
        }
        VideoProject project = projects.getProject(id);
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }

    private static ResponseEntity<Resource> serve(Path file, MediaType type, String downloadName) {
        if (!Files.isRegularFile(file)) return ResponseEntity.notFound().build();
        var response = ResponseEntity.ok().contentType(type);
        if (downloadName != null)
            response.header(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(downloadName).build().toString());
        return response.body(new FileSystemResource(file));
    }
}
