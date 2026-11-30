package com.curiosity.agent_backend.domain;

import java.util.List;

/**
 * Pipeline adımları, çalışma sırasıyla. Kalite kontrolleri ayrı adım değil;
 * her adım kendi çıktısını kodla doğrular (ör. SCRIPT = üret + doğrula + incele).
 * Her adım, ancak ön koşul adımları bitmişse çalışabilir.
 */
public enum StepType {
    SCRIPT,
    SPLIT(SCRIPT),
    VISUAL_PROMPTS(SPLIT),
    VOICE(SPLIT),
    IMAGES(VISUAL_PROMPTS),
    RENDER(VOICE, IMAGES),
    METADATA(VOICE), // bölüm zaman damgaları ses sürelerinden hesaplanır
    THUMBNAIL(METADATA),
    PUBLISH(RENDER, METADATA, THUMBNAIL),
    ARCHIVE(PUBLISH);

    private final List<StepType> requires;

    StepType(StepType... requires) {
        this.requires = List.of(requires);
    }

    public List<StepType> requires() {
        return requires;
    }
}
