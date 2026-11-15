package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.agent.AgentGateway;
import org.springframework.stereotype.Component;

@Component
class ScriptReviewHandler implements PipelineStepHandler {
    private final AgentGateway agent;

    ScriptReviewHandler(AgentGateway agent) {
        this.agent = agent;
    }

    @Override
    public StepType supportedType() {
        return StepType.SCRIPT_REVIEW;
    }

    @Override
    public Result execute(VideoProject project) {
        if (project.getRawScript() == null || project.getRawScript().isBlank())
            return Result.failed("İncelenecek senaryo yok. Senaryo üretin veya elle girin.");
        var review = agent.reviewScript(project.getTopic(), project.getRawScript());
        String log = "Editör değerlendirmesi: " + review.verdict();
        if (!review.hardErrors().isEmpty()) log += "\n\nKural ihlalleri:\n" + String.join("\n", review.hardErrors());
        if (!review.issues().isEmpty()) log += "\n\nNotlar:\n" + String.join("\n", review.issues());
        return review.approved() ? Result.done(log) : Result.failed(log);
    }
}
