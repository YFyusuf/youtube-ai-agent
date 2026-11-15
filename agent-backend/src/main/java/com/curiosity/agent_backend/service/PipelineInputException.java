package com.curiosity.agent_backend.service;

/** Business validation messages suitable for returning to the client. */
public class PipelineInputException extends IllegalArgumentException {
    public PipelineInputException(String message) {
        super(message);
    }
}
