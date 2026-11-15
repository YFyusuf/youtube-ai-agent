package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.agent.AgentGateway;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentGateway agent;

    public AgentController(AgentGateway agent) {
        this.agent = agent;
    }

    @GetMapping("/ping")
    public AgentGateway.Ping ping() {
        return agent.ping();
    }
}
