package com.curiosity.agent_backend.service;

public class PipelineConflict extends RuntimeException {
    public PipelineConflict(String message) {
        super(message);
    }
}
