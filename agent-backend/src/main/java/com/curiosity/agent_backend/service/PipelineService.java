package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.domain.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.curiosity.agent_backend.service.PipelineStepHandler.Result;

@Service
public class PipelineService {
    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);
    private final PipelineState state;
    private final Map<StepType, PipelineStepHandler> handlers;

    public PipelineService(PipelineState state, List<PipelineStepHandler> handlers) {
        this.state = state;
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(
                PipelineStepHandler::supportedType, Function.identity()));
    }

    public PipelineStep runStep(Long id) {
        var step = state.start(id);
        var handler = handlers.get(step.getType());
        Result result;
        try {
            result = handler == null
                    ? Result.failed("Bu adım türü henüz uygulanmadı: " + step.getType())
                    : handler.execute(step.getProject());
        } catch (AgentException | PipelineInputException ex) {
            result = Result.failed(ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Pipeline step failed project={} step={} type={} exception={}",
                    step.getProject().getId(), id, step.getType(), ex.getClass().getName());
            result = Result.failed("Adım tamamlanamadı. Kaydedilen çıktılar korunuyor.");
        }
        return state.finish(id, result);
    }
}
