package com.curiosity.agent_backend.domain;

import java.util.Locale;

/**
 * Seslendirme motoru (agent-python/voice_engines.py ile aynı adlar).
 * QWEN: Qwen3-TTS, varsayılan (Apache-2.0, ticari kullanım serbest).
 * XTTS: XTTS v2 (eski motor; model lisansı ticari kullanıma kapalı).
 */
public enum VoiceEngine {
    QWEN("Qwen3-TTS"),
    XTTS("XTTS v2");

    public static final VoiceEngine DEFAULT = QWEN;

    private final String label;

    VoiceEngine(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Boş → null (varsayılan); bilinmeyen ad → IllegalArgumentException. */
    public static VoiceEngine parse(String value) {
        if (value == null || value.isBlank()) return null;
        return valueOf(value.strip().toUpperCase(Locale.ROOT));
    }
}
