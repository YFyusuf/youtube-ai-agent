package com.curiosity.agent_backend.service;

import java.text.Normalizer;
import java.util.Locale;

/** Klasör adlarını dosya sistemi, ffmpeg ve Drive için güvenli ASCII slug'a çevirir. */
public final class Slugs {
    public static final int MAX_LENGTH = 60;
    public static final String PATTERN = "[a-z0-9]+(-[a-z0-9]+)*";

    private Slugs() {
    }

    // "Dyatlov Geçidi!!" -> "dyatlov-gecidi"
    public static String of(String raw) {
        if (raw == null) throw new PipelineInputException("Klasör adı boş olamaz.");
        String ascii = Normalizer.normalize(
                        raw.trim().toLowerCase(Locale.ROOT).replace('ı', 'i'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        String cleaned = ascii.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (cleaned.length() > MAX_LENGTH) cleaned = cleaned.substring(0, MAX_LENGTH).replaceAll("-+$", "");
        if (cleaned.isBlank())
            throw new PipelineInputException("Geçerli bir klasör adı üretilemedi.");
        if (cleaned.matches("con|prn|aux|nul|com[1-9]|lpt[1-9]"))
            throw new PipelineInputException("Bu klasör adı sistem tarafından kullanılıyor.");
        return cleaned;
    }

    public static boolean isValid(String slug) {
        return slug != null && slug.length() <= MAX_LENGTH && slug.matches(PATTERN);
    }
}
