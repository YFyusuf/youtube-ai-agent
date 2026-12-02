package com.curiosity.agent_backend.service;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Dizi senaryosundaki karakter replikleri: [ETİKET]: "konuşma" (agent-python/dialogue.py ile aynı biçim).
 * Spring sadece hangi karakterlerin konuştuğunu bilmek ister (onaylı sesleri gönderebilmek için).
 */
final class Dialogue {
    private static final Pattern SPEECH = Pattern.compile("\\[([A-Z0-9]+(?:_[A-Z0-9]+)*)]:\\s*\"[^\"]+\"");

    private Dialogue() {
    }

    private static final Pattern PROMPT_TAG = Pattern.compile("\\[([A-Z0-9]+(?:_[A-Z0-9]+)*)]");

    /** Görsel komutunda geçen karakter etiketleri ([ELIAS] stands ...), alfabetik. */
    static Set<String> promptTags(String prompt) {
        var tags = new TreeSet<String>();
        if (prompt == null) return tags;
        var matcher = PROMPT_TAG.matcher(prompt);
        while (matcher.find()) tags.add(matcher.group(1));
        return tags;
    }

    /** Metinde konuşan karakterlerin etiketleri (alfabetik). */
    static Set<String> tags(String text) {
        var tags = new TreeSet<String>();
        if (text == null) return tags;
        var matcher = SPEECH.matcher(text);
        while (matcher.find()) tags.add(matcher.group(1));
        return tags;
    }
}
