package com.curiosity.agent_backend.domain;

import java.util.Locale;

/**
 * Kanalın içerik türü. DOCUMENTARY: Curiosity gibi anlatıcılı belgesel (bugünkü hat).
 * SERIES: karakterli kurgu dizisi; dizi davranışları (karakter kartları, çok sesli seslendirme,
 * karakterli görseller) sonraki adımlarda bu türe bağlanacak.
 */
public enum ContentType {
    DOCUMENTARY,
    SERIES;

    public static final ContentType DEFAULT = DOCUMENTARY;

    /** Boş → null (varsayılan); bilinmeyen ad → IllegalArgumentException. */
    public static ContentType parse(String value) {
        if (value == null || value.isBlank()) return null;
        return valueOf(value.strip().toUpperCase(Locale.ROOT));
    }
}
