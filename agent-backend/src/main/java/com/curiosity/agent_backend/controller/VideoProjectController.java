package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.domain.PipelineStep;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.dto.CreateProjectRequest;
import com.curiosity.agent_backend.dto.PartResponse;
import com.curiosity.agent_backend.dto.ProjectDetailResponse;
import com.curiosity.agent_backend.dto.ProjectResponse;
import com.curiosity.agent_backend.dto.SaveScriptRequest;
import com.curiosity.agent_backend.dto.StepDetailResponse;
import com.curiosity.agent_backend.dto.StepResponse;
import com.curiosity.agent_backend.dto.UpdateFolderRequest;
import com.curiosity.agent_backend.dto.UpdatePartRequest;
import com.curiosity.agent_backend.dto.UpdateImagePromptRequest;
import com.curiosity.agent_backend.dto.UpdateMetadataRequest;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.service.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


import java.util.List;

@RestController
@RequestMapping("/api/projects")
public class VideoProjectController {

    private final VideoProjectService projectService;
    private final PipelineService pipelineService;

    private final PipelineState state;
    private final ScriptPartService parts;
    private final MediaService media;
    private final OutputPaths paths;
    private final MetadataService metadata;
    private final com.curiosity.agent_backend.service.SeriesService seriesService;
    private final ProjectDeletionService deletion;

    public VideoProjectController(VideoProjectService projectService,
                                  PipelineService pipelineService, PipelineState state,
                                  ScriptPartService parts, MediaService media, OutputPaths paths,
                                  MetadataService metadata,
                                  com.curiosity.agent_backend.service.SeriesService seriesService,
                                  ProjectDeletionService deletion) {
        this.seriesService = seriesService;
        this.deletion = deletion;
        this.projectService = projectService;
        this.pipelineService = pipelineService;
        this.state = state;
        this.parts = parts;
        this.media = media;
        this.paths = paths;
        this.metadata = metadata;
    }

    // Videoyu sil: kayıt + SSD'deki klasör (Drive arşivi ve stok kalır). Geri alınamaz; arayüz onay ister
    @DeleteMapping("/{id}")
    public java.util.Map<String, String> deleteProject(@PathVariable Long id) {
        var folder = deletion.delete(id);
        return folder == null ? java.util.Map.of() : java.util.Map.of("deletedFolder", folder);
    }

    @PostMapping
    public ResponseEntity<ProjectResponse> createProject(
            @Valid @RequestBody CreateProjectRequest request) {
        VideoProject project = request.seriesId() == null
                ? projectService.createProject(request.topic(), request.folderName(), request.channelId(), request.format())
                : seriesService.createEpisode(request.seriesId(), request.topic(), request.folderName(),
                        request.channelId(), request.format());
        return ResponseEntity.ok(ProjectResponse.from(project));
    }

    @PutMapping("/{id}/folder")
    public ProjectDetailResponse updateFolder(
            @PathVariable Long id,
            @Valid @RequestBody UpdateFolderRequest request) {
        VideoProject project = projectService.updateFolderName(id, request.folderName());
        return detail(project);
    }

    @GetMapping
    public List<ProjectResponse> getAllProjects() {
        return projectService.getAllProjects().stream()
                .map(ProjectResponse::from)
                .toList();
    }

    @GetMapping("/{id}")
    public ProjectDetailResponse getProject(@PathVariable Long id) {
        VideoProject project = projectService.getProject(id);
        return detail(project);
    }
    @PostMapping("/steps/{stepId}/run")
    public StepResponse runStep(@PathVariable Long stepId) {
        PipelineStep step = pipelineService.runStep(stepId);
        return StepResponse.from(step);
    }
    @GetMapping("/steps/{stepId}")
    public StepDetailResponse getStep(@PathVariable Long stepId) {
        PipelineStep step = state.getStep(stepId);
        return StepDetailResponse.from(step);
    }
    @PostMapping("/steps/{stepId}/script")
    public StepDetailResponse saveScript(
            @PathVariable Long stepId,
            @Valid @RequestBody SaveScriptRequest request) {
        PipelineStep step = state.saveScript(stepId, request.script());
        return StepDetailResponse.from(step);
    }

    @GetMapping("/{id}/parts")
    public List<PartResponse> getParts(@PathVariable Long id) {
        var current = parts.getParts(id);
        var images = parts.imagesByPart(current);
        return current.stream().map(p -> PartResponse.from(p, images.get(p.getId()))).toList();
    }

    @PutMapping("/parts/{partId}")
    public PartResponse updatePart(
            @PathVariable Long partId,
            @Valid @RequestBody UpdatePartRequest request) {
        return PartResponse.from(parts.updatePart(partId, request.text()), parts.imagesOf(partId));
    }

    @PostMapping("/parts/{partId}/tts")
    public PartResponse regeneratePartAudio(@PathVariable Long partId) {
        return PartResponse.from(media.regenerateAudio(partId), parts.imagesOf(partId));
    }

    // Bölümdeki tek görsel: komutunu düzenle / yeniden üret
    @PutMapping("/part-images/{imageId}")
    public PartResponse.Image updateImagePrompt(@PathVariable Long imageId,
                                                @RequestBody UpdateImagePromptRequest request) {
        // Vuruş (tür/sorgu bilgisi geldiyse) ya da belgesel görseli (sadece komut)
        if (request.source() != null || request.query() != null)
            return PartResponse.Image.from(parts.updateBeatImage(imageId, request.source(), request.prompt(), request.query()));
        return PartResponse.Image.from(parts.updateImagePrompt(imageId, request.prompt()));
    }

    // Kendi görselini yükle (JPG/PNG, en fazla 20 MB)
    @PostMapping(value = "/part-images/{imageId}/upload", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public PartResponse.Image uploadImage(@PathVariable Long imageId,
                                          @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        if (file.isEmpty()) throw new PipelineInputException("Görsel dosyası boş.");
        try (var in = file.getInputStream()) {
            return PartResponse.Image.from(media.uploadImage(imageId, in, file.getOriginalFilename(), file.getSize()));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException("Görsel yüklenemedi", ex);
        }
    }

    @PostMapping("/part-images/{imageId}/generate")
    public PartResponse.Image regenerateImage(@PathVariable Long imageId) {
        return PartResponse.Image.from(media.regenerateImage(imageId));
    }

    // Sahne görselini Veo ile hareketlendir (ücretli; tıklama onaydır). model: LITE | FAST
    @PostMapping("/part-images/{imageId}/video")
    public PartResponse.Image generateSceneVideo(@PathVariable Long imageId,
                                                 @RequestParam(defaultValue = "LITE") String model) {
        return PartResponse.Image.from(media.generateSceneVideo(imageId, model));
    }

    @DeleteMapping("/part-images/{imageId}/video")
    public PartResponse.Image removeSceneVideo(@PathVariable Long imageId) {
        return PartResponse.Image.from(media.removeSceneVideo(imageId));
    }

    // Veo modelleri ve tahmini fiyatları (arayüzdeki seçim)
    @GetMapping("/veo-models")
    public com.curiosity.agent_backend.agent.AgentGateway.VeoModels veoModels() {
        return media.veoModels();
    }

    /** Başlık seçimi / açıklama-etiket düzeltmesi (METADATA adımından sonra). */
    @PutMapping("/{id}/metadata")
    public ProjectDetailResponse updateMetadata(@PathVariable Long id,
                                                @Valid @RequestBody UpdateMetadataRequest request) {
        metadata.update(id, request.title(), request.description(), request.tags());
        return detail(projectService.getProject(id));
    }

    private ProjectDetailResponse detail(VideoProject project) {
        return ProjectDetailResponse.from(project, paths.projectDirectory(project));
    }
}
