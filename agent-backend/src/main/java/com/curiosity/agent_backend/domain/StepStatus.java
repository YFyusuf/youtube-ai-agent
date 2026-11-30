package com.curiosity.agent_backend.domain;

public enum StepStatus {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
    WAITING, // kullanıcıdan bir iş bekleniyor (ör. videoyu yükleyip linkini girmesi); motor durur
    SKIPPED
}