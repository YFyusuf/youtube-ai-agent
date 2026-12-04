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
        // Hızlı kesim (Short, kanal FAST): kod metni vuruşlara böler, model her vuruşa görsel seçer.
        // Dizi bölümünde kullanılmaz: vuruş planı karakter etiketlerini bilmez, sahneler karaktersiz kalırdı.
        if (RenderHandler.isFastEdit(project)) {
            var plan = agent.planBeats(project.getTopic(), texts,
                    AgentGateway.ChannelProfile.from(project.getChannel()), options.allowPaidApi());
            parts.applyBeats(project.getId(), plan.beats());
            long stock = plan.beats().stream().flatMap(List::stream).filter(b -> "stock".equals(b.source())).count();
            int total = plan.beats().stream().mapToInt(List::size).sum();
            return Result.done("Hızlı kesim: " + total + " vuruş (" + (total - stock) + " yapay görsel, " + stock
                    + " gerçek fotoğraf)." + LlmUsageText.line(plan.llm()));
        }
        // Dizi bölümü: görseller metne bağlı sahneler (her replik ayrı sahne, görselinde konuşan karakter);
        // kurgu her görseli sahnesinin ilk kelimesinde başlatır. Dizi dışı projeler aşağıdaki eski yoldan.
        if (project.getSeriesId() != null) {
            var cast = characters.findBySeriesIdOrderByOrderIndexAscIdAsc(project.getSeriesId()).stream()
                    .map(c -> new AgentGateway.SeriesCharacterInfo(c.getTag(), c.getName(), c.getPersonality())).toList();
            var plan = agent.planScenes(project.getTopic(), texts, project.getFormat().name(),
                    AgentGateway.ChannelProfile.from(project.getChannel()), cast, options.allowPaidApi());
            parts.applyBeats(project.getId(), plan.beats());
            int total = plan.beats().stream().mapToInt(List::size).sum();
            long speech = plan.beats().stream().flatMap(List::stream).filter(b -> "speech".equals(b.motion())).count();
            long ambient = plan.beats().stream().flatMap(List::stream).filter(b -> "ambient".equals(b.motion())).count();
            return Result.done("Sahne planı: " + total + " sahne (" + speech + " konuşma: karakter kartlarıyla video, "
                    + ambient + " hareketli ortam). Klipler Görseller adımında üretilir."
                    + LlmUsageText.line(plan.llm()));
        }
        // Her görselin komutu elle yazıldıysa modele gerek yok
        var images = parts.imagesByPart(current).values();
        if (images.stream().allMatch(list -> list.size() == ScriptPartService.IMAGES_PER_PART
                && list.stream().allMatch(i -> Boolean.TRUE.equals(i.getManualPrompt()))))
            return Result.done("Tüm görsellerde elle girilmiş komut var.");
        var response = agent.generateImagePrompts(project.getTopic(), texts, project.getFormat().name(),
                ScriptPartService.IMAGES_PER_PART, AgentGateway.ChannelProfile.from(project.getChannel()),
                options.allowPaidApi());
        parts.applyPrompts(project.getId(), response.prompts());
        return Result.done(texts.size() + " bölüm için " + texts.size() * ScriptPartService.IMAGES_PER_PART
                + " görsel komutu üretildi." + LlmUsageText.line(response.llm()));
    }
}
