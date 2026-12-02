package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.SeriesCharacter;
import com.curiosity.agent_backend.repository.SeriesCharacterRepository;
import com.curiosity.agent_backend.repository.SeriesRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Karakter kartı: karakterin referans görseli ve sesi. "Üret" her seferinde yeni bir aday ekler
 * (eskiler silinmez, karşılaştırılabilsin); kullanıcı birini onaylayınca image.jpg / voice.wav olarak
 * kopyalanır ve SeriesCharacter.imageFile / voiceFile dolar. Dosyalar assets/characters/series-{id}/{TAG}/.
 * Görsel: fal.ai Seedream (~$0,03). Ses: ses tarifinden Qwen VoiceDesign (yerelde, ücretsiz); bölümlerde
 * karakter onaylı sesten klonlanır. Üretim uzun bir dış çağrı: veritabanı işlemi açık tutulmaz.
 */
@Service
public class CharacterCardService {
    /** Kartın iki parçası: aday dosya adı kalıbı ve onaylı dosya adı. */
    public enum Kind {
        IMAGE("candidate-", ".jpg", "image.jpg"),
        VOICE("voice-candidate-", ".wav", "voice.wav");

        private final String prefix;
        private final String ext;
        private final String approved;
        private final Pattern candidate;

        Kind(String prefix, String ext, String approved) {
            this.prefix = prefix;
            this.ext = ext;
            this.approved = approved;
            this.candidate = Pattern.compile(Pattern.quote(prefix) + "\\d{14}(-\\d+)?" + Pattern.quote(ext));
        }
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final SeriesCharacterRepository characters;
    private final SeriesRepository series;
    private final AgentGateway agent;
    private final OutputPaths paths;

    public CharacterCardService(SeriesCharacterRepository characters, SeriesRepository series, AgentGateway agent,
                                OutputPaths paths) {
        this.characters = characters;
        this.series = series;
        this.agent = agent;
        this.paths = paths;
    }

    /** Yeni görsel adayı üretir (fal.ai Seedream, ~$0,03). Döner: adaylar, en yenisi önce. */
    public List<String> generateImage(Long characterId) {
        var character = character(characterId);
        if (blank(character.getAppearance()))
            throw new PipelineInputException("Önce karakterin görünüş tarifini yaz ve kaydet.");
        var owner = series.findById(character.getSeriesId()).orElseThrow();
        var target = newCandidate(character, Kind.IMAGE);
        var result = agent.characterImage(character.getName(), character.getAppearance(), target.toString(),
                AgentGateway.ChannelProfile.from(owner.getChannel()));
        if (result == null || !Files.isRegularFile(target)) throw new AgentException();
        return candidates(characterId, Kind.IMAGE);
    }

    /** Ses tarifinden yeni ses adayı üretir (Qwen VoiceDesign, yerelde). Döner: adaylar, en yenisi önce. */
    public List<String> generateVoice(Long characterId) {
        var character = character(characterId);
        if (blank(character.getVoiceDescription()))
            throw new PipelineInputException("Önce karakterin ses tarifini yaz ve kaydet.");
        var target = newCandidate(character, Kind.VOICE);
        var result = agent.characterVoice(character.getVoiceDescription(), target.toString());
        if (result == null || !Files.isRegularFile(target)) throw new AgentException();
        return candidates(characterId, Kind.VOICE);
    }

    /** Adaylar (dosya adları), en yenisi önce. */
    public List<String> candidates(Long characterId, Kind kind) {
        var dir = dir(character(characterId));
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(f -> f.getFileName().toString()).filter(n -> kind.candidate.matcher(n).matches())
                    .sorted(Comparator.reverseOrder()).toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Seçilen adayı onaylı dosya yapar (image.jpg / voice.wav); öncekinin yerine geçer. */
    @Transactional
    public SeriesCharacter approve(Long characterId, Kind kind, String candidate) {
        var character = character(characterId);
        var source = candidateFile(character, kind, candidate)
                .orElseThrow(() -> new PipelineInputException("Aday bulunamadı: " + candidate));
        var target = dir(character).resolve(kind.approved);
        try {
            var tmp = Files.createTempFile(target.getParent(), "approve-", ".tmp");
            Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        var stored = target.toString().replace('\\', '/');
        if (kind == Kind.IMAGE) character.setImageFile(stored);
        else character.setVoiceFile(stored);
        return characters.save(character);
    }

    public Optional<Path> approved(Long characterId, Kind kind) {
        var character = character(characterId);
        var file = kind == Kind.IMAGE ? character.getImageFile() : character.getVoiceFile();
        if (file == null) return Optional.empty();
        var path = Path.of(file);
        return paths.isInsideWorkspace(path) && Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
    }

    public Optional<Path> candidate(Long characterId, Kind kind, String candidate) {
        return candidateFile(character(characterId), kind, candidate);
    }

    // Görsel kısayolları (3B'deki adlar; testler ve controller kullanır)
    public List<String> imageCandidates(Long characterId) { return candidates(characterId, Kind.IMAGE); }
    public SeriesCharacter approveImage(Long characterId, String file) { return approve(characterId, Kind.IMAGE, file); }
    public Optional<Path> approvedImage(Long characterId) { return approved(characterId, Kind.IMAGE); }
    public Optional<Path> imageCandidate(Long characterId, String file) { return candidate(characterId, Kind.IMAGE, file); }

    // Ad kalıba uymuyorsa (../ gibi) hiç dosya aranmaz
    private Optional<Path> candidateFile(SeriesCharacter character, Kind kind, String candidate) {
        if (candidate == null || !kind.candidate.matcher(candidate).matches()) return Optional.empty();
        var file = dir(character).resolve(candidate);
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    private Path dir(SeriesCharacter character) {
        return Path.of(paths.characterDir(character.getSeriesId(), character.getTag()));
    }

    private Path newCandidate(SeriesCharacter character, Kind kind) {
        var dir = dir(character);
        var stamp = LocalDateTime.now().format(STAMP);
        var file = dir.resolve(kind.prefix + stamp + kind.ext);
        for (int i = 2; Files.exists(file); i++) file = dir.resolve(kind.prefix + stamp + "-" + i + kind.ext);
        return file;
    }

    private SeriesCharacter character(Long id) {
        return characters.findById(id).orElseThrow(() -> new PipelineInputException("Karakter bulunamadı: " + id));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
