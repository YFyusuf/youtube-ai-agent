package com.curiosity.agent_backend.agent;

public class AgentException extends RuntimeException {
    public AgentException() {
        this(null);
    }

    public AgentException(Throwable cause) {
        super("Python agent isteği tamamlanamadı. Servis durumunu kontrol edip tekrar deneyin.", cause);
    }
}
