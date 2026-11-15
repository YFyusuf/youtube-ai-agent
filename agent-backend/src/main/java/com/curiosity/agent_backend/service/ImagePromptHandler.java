package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.agent.AgentGateway;
import org.springframework.stereotype.Component;

@Component
class ImagePromptHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;

    ImagePromptHandler(AgentGateway agent, ScriptPartService parts) {
        this.agent = agent;
        this.parts = parts;
    }

    @Override
    public StepType supportedType() {
        return StepType.IMAGE_PROMPT;
    }

    @Override
    public Result execute(VideoProject project) {
        var current = parts.getParts(project.getId());
        var texts = current.stream().map(ScriptPart::getText).toList();
        if (texts.isEmpty() || texts.stream().anyMatch(t -> t == null || t.isBlank()))
            return Result.failed("Geçerli part yok. Önce SCRIPT_SPLIT çalıştırılmalı.");
        if (current.stream().allMatch(part -> Boolean.TRUE.equals(part.getManualImagePrompt())))
            return Result.done("Tüm partlarda elle girilmiş görsel prompt var.");
        var response = agent.generateImagePrompts(project.getTopic(), texts);
        parts.applyPrompts(project.getId(), response.prompts());
        return Result.done(texts.size() + " part için görsel prompt üretildi.");
    }
}
