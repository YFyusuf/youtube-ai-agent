package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

/** THUMBNAIL adımı: 3 kapak adayı üret, ilkini seç (kullanıcı arayüzden değiştirebilir). */
@Component
class ThumbnailHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;
    private final ThumbnailService thumbnails;
    private final OutputPaths paths;

    ThumbnailHandler(AgentGateway agent, ScriptPartService parts, ThumbnailService thumbnails, OutputPaths paths) {
        this.agent = agent;
        this.parts = parts;
        this.thumbnails = thumbnails;
        this.paths = paths;
    }

    @Override
    public StepType supportedType() {
        return StepType.THUMBNAIL;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        var metadata = project.getMetadata();
        if (metadata == null || metadata.getTitle() == null)
            return Result.failed("Başlık yok. Önce METADATA adımı çalışmalı.");
        var texts = parts.getParts(project.getId()).stream().map(ScriptPart::getText).toList();
        var result = agent.generateThumbnails(project.getTopic(), metadata.getTitle(), texts,
                paths.thumbnailsDir(project), paths.fontsDir(), project.getFormat().name(), AgentGateway.ChannelProfile.from(project.getChannel()), options.allowPaidApi());
        if (!result.valid())
            return Result.failed("Kapak adayları kurallara uymadı (" + result.attempts() + " deneme):\n"
                    + String.join("\n", result.errors()) + LlmUsageText.line(result.llm()));

        thumbnails.store(project.getId(), result.candidates().stream().map(AgentGateway.ThumbnailCandidate::file).toList());
        var lines = new StringBuilder();
        for (int i = 0; i < result.candidates().size(); i++) {
            var text = result.candidates().get(i).lines();
            // 3. aday minimal: yazısız olabilir
            lines.append(i + 1).append(". ").append(text == null || text.isEmpty() ? "(yazısız, minimal)"
                    : String.join(" / ", text)).append('\n');
        }
        return Result.done(result.candidates().size() + " kapak adayı hazır (font: " + result.font() + "). "
                + "İlki seçili; değiştirmek için adım kartında başka bir kapağa tıkla.\n" + lines.toString().strip()
                + LlmUsageText.line(result.llm()));
    }
}
