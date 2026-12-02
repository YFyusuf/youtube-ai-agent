package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.repository.SeriesCharacterRepository;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
class ImagePromptHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;
    private final SeriesCharacterRepository characters;

    ImagePromptHandler(AgentGateway agent, ScriptPartService parts, SeriesCharacterRepository characters) {
        this.agent = agent;
        this.parts = parts;
        this.characters = characters;
    }

    @Override
    public StepType supportedType() {
        return StepType.VISUAL_PROMPTS;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var current = parts.getParts(project.getId());
        var texts = current.stream().map(ScriptPart::getText).toList();
        if (texts.isEmpty() || texts.stream().anyMatch(t -> t == null || t.isBlank()))
            return Result.failed("Geçerli part yok. Önce SPLIT çalıştırılmalı.");
        // Hızlı kesim (Short, kanal FAST): kod metni vuruşlara böler, model her vuruşa görsel seçer
        if (project.getFormat() == com.curiosity.agent_backend.domain.VideoFormat.SHORT
                && project.getChannel() != null && project.getChannel().isFastEdit()) {
            var plan = agent.planBeats(project.getTopic(), texts,
                    AgentGateway.ChannelProfile.from(project.getChannel()), options.allowPaidApi());
            parts.applyBeats(project.getId(), plan.beats());
            long stock = plan.beats().stream().flatMap(List::stream).filter(b -> "stock".equals(b.source())).count();
            int total = plan.beats().stream().mapToInt(List::size).sum();
            return Result.done("Hızlı kesim: " + total + " vuruş (" + (total - stock) + " yapay görsel, " + stock
                    + " gerçek fotoğraf)." + LlmUsageText.line(plan.llm()));
        }
        // Her görselin komutu elle yazıldıysa modele gerek yok
        var images = parts.imagesByPart(current).values();
        if (images.stream().allMatch(list -> list.size() == ScriptPartService.IMAGES_PER_PART
                && list.stream().allMatch(i -> Boolean.TRUE.equals(i.getManualPrompt()))))
            return Result.done("Tüm görsellerde elle girilmiş komut var.");
        var profile = AgentGateway.ChannelProfile.from(project.getChannel());
        // Dizi bölümü: karakter geçen görsel komutta [ETİKET] ile yazılır (görünüş onaylı karttan gelir)
        var cast = project.getSeriesId() == null ? List.<AgentGateway.SeriesCharacterInfo>of()
                : characters.findBySeriesIdOrderByOrderIndexAscIdAsc(project.getSeriesId()).stream()
                .map(c -> new AgentGateway.SeriesCharacterInfo(c.getTag(), c.getName(), c.getPersonality())).toList();
        var response = cast.isEmpty()
                ? agent.generateImagePrompts(project.getTopic(), texts, project.getFormat().name(),
                        ScriptPartService.IMAGES_PER_PART, profile, options.allowPaidApi())
                : agent.generateEpisodeImagePrompts(project.getTopic(), texts, project.getFormat().name(),
                        ScriptPartService.IMAGES_PER_PART, profile, cast, options.allowPaidApi());
        parts.applyPrompts(project.getId(), response.prompts());
        long withCharacters = response.prompts().stream().flatMap(List::stream)
                .filter(p -> !Dialogue.promptTags(p).isEmpty()).count();
        return Result.done(texts.size() + " bölüm için " + texts.size() * ScriptPartService.IMAGES_PER_PART
                + " görsel komutu üretildi." + (cast.isEmpty() ? "" : " Karakterli sahne: " + withCharacters + ".")
                + LlmUsageText.line(response.llm()));
    }
}
