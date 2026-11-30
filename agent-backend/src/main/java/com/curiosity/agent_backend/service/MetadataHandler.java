package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoMetadata;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

/** METADATA adımı: başlık adayları, açıklama (+bölümler, hashtag), etiketler. */
@Component
class MetadataHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;
    private final MetadataService metadata;

    MetadataHandler(AgentGateway agent, ScriptPartService parts, MetadataService metadata) {
        this.agent = agent;
        this.parts = parts;
        this.metadata = metadata;
    }

    @Override
    public StepType supportedType() {
        return StepType.METADATA;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var current = parts.getParts(project.getId());
        if (current.isEmpty()) return Result.failed("Part yok. Önce SPLIT çalıştırılmalı.");
        boolean isLong = project.getFormat() != VideoFormat.SHORT;
        var missingAudio = current.stream().filter(p -> p.getAudioFile() == null).findFirst();
        if (isLong && missingAudio.isPresent())
            return Result.failed("Part " + missingAudio.get().getOrderIndex()
                    + " için ses yok. Bölüm zamanları ses sürelerinden hesaplanır; önce seslendirmeyi tamamla.");

        var result = agent.generateMetadata(project.getTopic(),
                current.stream().map(p -> new AgentGateway.MetadataPart(p.getText(), p.getAudioFile())).toList(),
                project.getFormat().name(), AgentGateway.ChannelProfile.from(project.getChannel()), options.allowPaidApi());
        if (!result.valid())
            return Result.failed("Metadata kurallara uymadı (" + result.attempts() + " deneme):\n"
                    + String.join("\n", result.errors()) + LlmUsageText.line(result.llm()));

        metadata.store(project.getId(), new VideoMetadata(result.title(), result.titles(),
                result.description(), result.tags()));
        return Result.done("Başlık: " + result.title() + "\n"
                + result.titles().size() + " başlık adayı, " + result.tags().size() + " etiket, "
                + result.chapters().size() + " bölüm (" + result.attempts() + " deneme)."
                + "\nBaşlığı seçip düzenlemek için adım kartındaki formu kullan."
                + LlmUsageText.line(result.llm()));
    }
}
