package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import org.springframework.stereotype.Component;

@Component
class ImageGenerateHandler implements PipelineStepHandler {
    private final MediaService media;

    ImageGenerateHandler(MediaService media) {
        this.media = media;
    }

    @Override
    public StepType supportedType() {
        return StepType.IMAGES;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        return media.generate(project, supportedType());
    }
}
