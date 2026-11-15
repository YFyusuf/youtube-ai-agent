package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.agent.AgentException;
import org.springframework.stereotype.Component;

@Component
class ScriptGenerateHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final PipelineState state;

    ScriptGenerateHandler(AgentGateway agent, PipelineState state) {
        this.agent = agent;
        this.state = state;
    }

    @Override
    public StepType supportedType() {
        return StepType.SCRIPT_GENERATE;
    }

    @Override
    public Result execute(VideoProject project) {
        var response = agent.generateScript(project.getTopic());
        if (response.script() == null || response.script().isBlank()) throw new AgentException();
        state.storeGeneratedScript(project.getId(), response.script());
        return response.valid()
                ? Result.done("Senaryo doğrulandı (" + response.attempts() + " deneme, " + response.script().length() + " karakter).")
                : Result.failed("Senaryo doğrulanamadı.\n" + String.join("\n", response.errors()));
    }
}
