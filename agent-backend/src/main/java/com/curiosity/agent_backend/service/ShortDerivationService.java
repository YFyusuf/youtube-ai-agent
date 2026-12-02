package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Uzun videodan Short türetme: model uzun senaryodan ayrı Short olacak anlar önerir,
 * kullanıcı birini seçince aynı kanalda kaynağa bağlı yeni bir Short projesi açılır.
 * Short'un senaryosu SCRIPT adımında kaynaktan yazılır (ScriptGenerateHandler).
 */
@Service
public class ShortDerivationService {
    public record Idea(String title, String hook, String angle) {}
    public record Ideas(List<Idea> ideas, String llm) {}

    private final VideoProjectRepository projects;
    private final VideoProjectService projectService;
    private final AgentGateway agent;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public ShortDerivationService(VideoProjectRepository projects, VideoProjectService projectService,
                                  AgentGateway agent, TransactionTemplate tx, JsonMapper json) {
        this.projects = projects;
        this.projectService = projectService;
        this.agent = agent;
        this.tx = tx;
        this.json = json;
    }

    /** Kaydedilmiş fikirler (yoksa boş liste). */
    @Transactional(readOnly = true)
    public List<Idea> savedIdeas(Long longId) {
        var raw = projectService.getProject(longId).getShortIdeas();
        return raw == null ? List.of() : json.readValue(raw, new TypeReference<List<Idea>>() {});
    }

    /** Modelden yeni fikirler ister ve saklar. Model çağrısı sürerken proje kilitlenmez. */
    public Ideas generateIdeas(Long longId, boolean allowPaidApi) {
        var source = sourceOf(longId);
        var result = agent.shortIdeas(source.getTopic(), source.getRawScript(),
                AgentGateway.ChannelProfile.from(source.getChannel()), allowPaidApi);
        var ideas = result.ideas().stream().map(i -> new Idea(i.title(), i.hook(), i.angle())).toList();
        tx.executeWithoutResult(status -> {
            var locked = projects.lockById(longId).orElseThrow();
            locked.setShortIdeas(json.writeValueAsString(ideas));
        });
        return new Ideas(ideas, LlmUsageText.line(result.llm()).strip());
    }

    /** Seçilen fikirden kaynağa bağlı Short projesi açar (aynı kanal). */
    @Transactional
    public VideoProject createShort(Long longId, Idea idea) {
        return createShort(longId, idea, null);
    }

    /**
     * Seçilen fikirden kaynağa bağlı Short projesi açar. targetChannelId: Short'un açılacağı kanal
     * (ör. ayrı TikTok/IG kanalı); null = kaynağın kanalı. Senaryo, ses ve görseller hedef kanalın
     * profili, sesi ve motoruyla üretilir; gerçekler kaynak senaryodan gelir.
     */
    @Transactional
    public VideoProject createShort(Long longId, Idea idea, Long targetChannelId) {
        if (idea == null || blank(idea.title()) || blank(idea.hook()) || blank(idea.angle()))
            throw new PipelineInputException("Short için başlık, kanca ve odak gerekli.");
        var source = sourceOf(longId);
        var title = idea.title().trim();
        var channelId = targetChannelId == null ? source.getChannel().getId() : targetChannelId;
        var created = projectService.createProject(title, uniqueFolder(title), channelId, VideoFormat.SHORT);
        created.setSourceProjectId(source.getId());
        created.setShortHook(idea.hook().trim());
        created.setShortAngle(idea.angle().trim());
        return projects.save(created);
    }

    @Transactional(readOnly = true)
    public List<VideoProject> derivedShorts(Long longId) {
        return projects.findBySourceProjectIdOrderByCreatedAtAsc(longId);
    }

    private VideoProject sourceOf(Long longId) {
        var source = projectService.getProject(longId);
        if (source.getFormat() != VideoFormat.LONG)
            throw new PipelineInputException("Short sadece uzun videodan türetilebilir.");
        if (blank(source.getRawScript()))
            throw new PipelineInputException("Önce uzun videonun senaryosu yazılmalı.");
        return source;
    }

    // Aynı başlıktan ikinci Short: the-knock, the-knock-2 ...
    private String uniqueFolder(String title) {
        var base = Slugs.of(title);
        var folder = base;
        for (int i = 2; projects.existsByFolderNameIgnoreCase(folder); i++) folder = base + "-" + i;
        return folder;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
