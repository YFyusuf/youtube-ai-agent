package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.domain.Series;
import com.curiosity.agent_backend.dto.SeriesResponse;
import com.curiosity.agent_backend.service.CharacterCardService;
import com.curiosity.agent_backend.service.SeriesService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Diziler ve karakterleri (Diziler sayfası). */
@RestController
@RequestMapping("/api/series")
public class SeriesController {
    public record CreateSeriesRequest(Long channelId, String name, String premise, Integer dialogueShare) {}

    private final SeriesService series;
    private final CharacterCardService cards;

    public SeriesController(SeriesService series, CharacterCardService cards) {
        this.series = series;
        this.cards = cards;
    }

    // channelId verilirse sadece o kanalın dizileri
    @GetMapping
    public List<SeriesResponse> list(@RequestParam(required = false) Long channelId) {
        return series.list(channelId).stream().map(this::response).toList();
    }

    @PostMapping
    public SeriesResponse create(@RequestBody CreateSeriesRequest request) {
        return response(series.create(request.channelId(),
                new SeriesService.SeriesInput(request.name(), request.premise(), request.dialogueShare())));
    }

    @PutMapping("/{id}")
    public SeriesResponse update(@PathVariable Long id, @RequestBody SeriesService.SeriesInput input) {
        return response(series.update(id, input));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        series.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/characters")
    public SeriesResponse.Character addCharacter(@PathVariable Long id,
                                                 @RequestBody SeriesService.CharacterInput input) {
        return SeriesResponse.Character.from(series.addCharacter(id, input));
    }

    @PutMapping("/characters/{characterId}")
    public SeriesResponse.Character updateCharacter(@PathVariable Long characterId,
                                                    @RequestBody SeriesService.CharacterInput input) {
        return SeriesResponse.Character.from(series.updateCharacter(characterId, input));
    }

    @DeleteMapping("/characters/{characterId}")
    public ResponseEntity<Void> deleteCharacter(@PathVariable Long characterId) {
        series.deleteCharacter(characterId);
        return ResponseEntity.noContent().build();
    }

    // ---- Karakter kartı: görsel ----

    // Yeni aday üretir (fal.ai, ~$0,03); döner: adaylar, en yenisi önce
    @PostMapping("/characters/{characterId}/image-candidates")
    public List<String> generateImage(@PathVariable Long characterId) {
        return cards.generateImage(characterId);
    }

    @GetMapping("/characters/{characterId}/image-candidates")
    public List<String> imageCandidates(@PathVariable Long characterId) {
        return cards.imageCandidates(characterId);
    }

    @GetMapping("/characters/{characterId}/image-candidates/{file}")
    public ResponseEntity<Resource> imageCandidate(@PathVariable Long characterId, @PathVariable String file) {
        return serve(cards.imageCandidate(characterId, file));
    }

    public record ApproveRequest(String file) {}

    @PutMapping("/characters/{characterId}/image")
    public SeriesResponse.Character approveImage(@PathVariable Long characterId, @RequestBody ApproveRequest request) {
        return SeriesResponse.Character.from(cards.approveImage(characterId, request.file()));
    }

    @GetMapping("/characters/{characterId}/image")
    public ResponseEntity<Resource> image(@PathVariable Long characterId) {
        return serve(cards.approvedImage(characterId));
    }

    // ---- Karakter kartı: ses ----

    // Ses tarifinden yeni aday (yerelde, ~30 sn; ilk seferde model iner); döner: adaylar, en yenisi önce
    @PostMapping("/characters/{characterId}/voice-candidates")
    public List<String> generateVoice(@PathVariable Long characterId) {
        return cards.generateVoice(characterId);
    }

    @GetMapping("/characters/{characterId}/voice-candidates")
    public List<String> voiceCandidates(@PathVariable Long characterId) {
        return cards.candidates(characterId, CharacterCardService.Kind.VOICE);
    }

    @GetMapping("/characters/{characterId}/voice-candidates/{file}")
    public ResponseEntity<Resource> voiceCandidate(@PathVariable Long characterId, @PathVariable String file) {
        return serve(cards.candidate(characterId, CharacterCardService.Kind.VOICE, file));
    }

    @PutMapping("/characters/{characterId}/voice")
    public SeriesResponse.Character approveVoice(@PathVariable Long characterId, @RequestBody ApproveRequest request) {
        return SeriesResponse.Character.from(cards.approve(characterId, CharacterCardService.Kind.VOICE, request.file()));
    }

    @GetMapping("/characters/{characterId}/voice")
    public ResponseEntity<Resource> voice(@PathVariable Long characterId) {
        return serve(cards.approved(characterId, CharacterCardService.Kind.VOICE));
    }

    private static ResponseEntity<Resource> serve(Optional<Path> file) {
        if (file.isEmpty()) return ResponseEntity.notFound().build();
        var resource = new FileSystemResource(file.get());
        var type = MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM);
        // Onaylı görsel aynı adla değişebilir: tarayıcı eskisini göstermesin
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noCache()).body(resource);
    }

    private SeriesResponse response(Series s) {
        return SeriesResponse.from(s, series.episodeCount(s.getId()), series.charactersOf(s.getId()));
    }
}
