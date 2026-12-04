package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.ContentType;
import com.curiosity.agent_backend.domain.Series;
import com.curiosity.agent_backend.domain.SeriesCharacter;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.ChannelRepository;
import com.curiosity.agent_backend.repository.SeriesCharacterRepository;
import com.curiosity.agent_backend.repository.SeriesRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/**
 * Diziler ve karakterleri: ekle, düzenle, sil. Dizi sadece Dizi türündeki kanala eklenir.
 * Karakter etiketi (senaryodaki [MIRA]) addan üretilir, dizide tekildir ve sonra değişmez:
 * değişirse eski bölümlerin replikleri karaktersiz kalırdı.
 */
@Service
public class SeriesService {
    // dialogueShare: konuşma payı sınırı (yüzde); null = varsayılan
    public record SeriesInput(String name, String premise, Integer dialogueShare) {
        public SeriesInput(String name, String premise) {
            this(name, premise, null);
        }
    }

    // Agent'taki dialogue.DIALOGUE_SHARE_RANGE ile aynı
    static final int MIN_DIALOGUE_SHARE = 10;
    static final int MAX_DIALOGUE_SHARE = 90;
    public record CharacterInput(String name, String appearance, String personality, String voiceDescription) {}

    static final int MAX_TEXT = 4000;

    private final SeriesRepository series;
    private final SeriesCharacterRepository characters;
    private final ChannelRepository channels;
    private final VideoProjectRepository projects;
    private final VideoProjectService projectService;

    public SeriesService(SeriesRepository series, SeriesCharacterRepository characters, ChannelRepository channels,
                         VideoProjectRepository projects, VideoProjectService projectService) {
        this.series = series;
        this.characters = characters;
        this.channels = channels;
        this.projects = projects;
        this.projectService = projectService;
    }

    @Transactional(readOnly = true)
    public List<Series> list(Long channelId) {
        return channelId == null ? series.findAllByOrderByNameAsc() : series.findByChannelIdOrderByNameAsc(channelId);
    }

    @Transactional(readOnly = true)
    public Series get(Long id) {
        return series.findById(id).orElseThrow(() -> new PipelineInputException("Dizi bulunamadı: " + id));
    }

    @Transactional(readOnly = true)
    public List<SeriesCharacter> charactersOf(Long seriesId) {
        return characters.findBySeriesIdOrderByOrderIndexAscIdAsc(seriesId);
    }

    @Transactional(readOnly = true)
    public long episodeCount(Long seriesId) {
        return projects.countBySeriesId(seriesId);
    }

    @Transactional
    public Series create(Long channelId, SeriesInput input) {
        var channel = channels.findById(channelId == null ? -1L : channelId)
                .orElseThrow(() -> new PipelineInputException("Kanal bulunamadı: " + channelId));
        if (channel.effectiveContentType() != ContentType.SERIES)
            throw new PipelineInputException("Dizi sadece içerik türü 'Dizi' olan kanala eklenebilir. "
                    + "Ayarlar > Kanallar'dan kanalın türünü değiştir.");
        var created = new Series();
        created.setChannel(channel);
        apply(created, input);
        return series.save(created);
    }

    @Transactional
    public Series update(Long id, SeriesInput input) {
        var existing = get(id);
        apply(existing, input);
        return existing;
    }

    // Bölümü olan dizi silinmez (projeler dizisiz kalırdı)
    @Transactional
    public void delete(Long id) {
        var existing = get(id);
        if (projects.countBySeriesId(id) > 0)
            throw new PipelineConflict("Bu dizinin bölümleri var; dizi silinemez.");
        characters.deleteBySeriesId(id);
        series.delete(existing);
    }

    /**
     * Dizinin bir sonraki bölümünü açar (numara son bölüm + 1). Proje dizinin kanalında açılır;
     * başka kanal istenirse reddedilir. Proje oluşturma ile bölüm bağlama aynı işlemde.
     */
    @Transactional
    public VideoProject createEpisode(Long seriesId, String topic, String folderName, Long channelId,
                                      VideoFormat format) {
        var target = get(seriesId);
        if (channelId != null && !channelId.equals(target.getChannel().getId()))
            throw new PipelineInputException("Dizi bu kanala ait değil: " + target.getName());
        var project = projectService.createProject(topic, folderName, target.getChannel().getId(), format);
        var last = projects.lastEpisode(seriesId);
        project.setSeriesId(seriesId);
        project.setEpisodeNumber(last == null ? 1 : last + 1);
        return projects.save(project);
    }

    @Transactional
    public SeriesCharacter addCharacter(Long seriesId, CharacterInput input) {
        get(seriesId);
        var character = new SeriesCharacter();
        character.setSeriesId(seriesId);
        character.setName(requireName(input == null ? null : input.name()));
        character.setTag(tagOf(character.getName()));
        if (characters.existsBySeriesIdAndTag(seriesId, character.getTag()))
            throw new PipelineConflict("Bu dizide aynı etiketli karakter var: " + character.getTag());
        applyTexts(character, input);
        character.setOrderIndex(characters.findBySeriesIdOrderByOrderIndexAscIdAsc(seriesId).size() + 1);
        return characters.save(character);
    }

    // Ad değişebilir, etiket değişmez (senaryolardaki replikler kopmasın)
    @Transactional
    public SeriesCharacter updateCharacter(Long characterId, CharacterInput input) {
        var character = character(characterId);
        if (input == null) return character;
        if (input.name() != null) character.setName(requireName(input.name()));
        applyTexts(character, input);
        return character;
    }

    @Transactional
    public void deleteCharacter(Long characterId) {
        characters.delete(character(characterId));
    }

    private SeriesCharacter character(Long id) {
        return characters.findById(id).orElseThrow(() -> new PipelineInputException("Karakter bulunamadı: " + id));
    }

    /** "Mira Vale" → "MIRA_VALE": senaryoda [MIRA_VALE]: ... olarak geçer. */
    static String tagOf(String name) {
        return Slugs.of(name).toUpperCase(Locale.ROOT).replace('-', '_');
    }

    private static void apply(Series target, SeriesInput input) {
        if (input == null) throw new PipelineInputException("Dizi bilgisi boş.");
        target.setName(requireName(input.name()));
        target.setPremise(text(input.premise()));
        var share = input.dialogueShare();
        if (share != null && (share < MIN_DIALOGUE_SHARE || share > MAX_DIALOGUE_SHARE))
            throw new PipelineInputException("Konuşma payı %" + MIN_DIALOGUE_SHARE + " ile %" + MAX_DIALOGUE_SHARE
                    + " arasında olmalı (boş = varsayılan %35).");
        target.setDialogueShare(share);
    }

    private static void applyTexts(SeriesCharacter target, CharacterInput input) {
        if (input == null) return;
        target.setAppearance(text(input.appearance()));
        target.setPersonality(text(input.personality()));
        target.setVoiceDescription(text(input.voiceDescription()));
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) throw new PipelineInputException("Ad boş olamaz.");
        if (name.trim().length() > 80) throw new PipelineInputException("Ad en fazla 80 karakter olabilir.");
        return name.trim();
    }

    private static String text(String value) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > MAX_TEXT)
            throw new PipelineInputException("Metin alanları en fazla " + MAX_TEXT + " karakter olabilir.");
        return value.strip();
    }
}
