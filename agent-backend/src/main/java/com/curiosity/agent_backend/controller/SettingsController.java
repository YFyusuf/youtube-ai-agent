package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.service.WorkspaceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ayarlar ekranı: çalışma alanı özeti (sadece okur). */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {
    private final WorkspaceService workspace;
    private final AgentGateway agent;

    public SettingsController(WorkspaceService workspace, AgentGateway agent) {
        this.workspace = workspace;
        this.agent = agent;
    }

    /** Kanal profilinin varsayılan metinleri (agent'tan); profil düzenlerken başlangıç olarak gösterilir. */
    @GetMapping("/profile-defaults")
    public java.util.Map<String, Object> profileDefaults() {
        return agent.profileDefaults();
    }

    @GetMapping("/workspace")
    public WorkspaceService.Summary workspace() {
        return workspace.summary();
    }
}
