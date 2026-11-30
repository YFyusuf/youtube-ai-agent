package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.agent.AgentGateway;
import org.springframework.stereotype.Component;

@Component
class ScriptSplitHandler implements PipelineStepHandler {
    private final AgentGateway agent;
    private final ScriptPartService parts;

    ScriptSplitHandler(AgentGateway agent, ScriptPartService parts) {
        this.agent = agent;
        this.parts = parts;
    }

    @Override
    public StepType supportedType() {
        return StepType.SPLIT;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        if (project.getRawScript() == null || project.getRawScript().isBlank())
            return Result.failed("Bölünecek senaryo yok.");
        var split = agent.splitScript(project.getRawScript(), project.getFormat().name());
        parts.replaceParts(project, split.parts());
        return Result.done(("manual".equals(split.mode()) ? "Elle konan ayraçlardan" : "Otomatik bölmeyle")
                + " " + split.parts().size() + " part alındı.");
    }
}
