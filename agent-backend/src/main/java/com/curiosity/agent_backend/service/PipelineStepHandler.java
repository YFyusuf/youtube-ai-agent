package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;

public interface PipelineStepHandler {
    StepType supportedType();
    Result execute(VideoProject project);

    record Result(StepStatus status, String log) {
        static Result done(String log) { return new Result(StepStatus.DONE, log); }
        static Result failed(String log) { return new Result(StepStatus.FAILED, log); }
    }
}
