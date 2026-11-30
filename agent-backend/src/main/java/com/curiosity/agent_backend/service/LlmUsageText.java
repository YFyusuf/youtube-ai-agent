package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;

import java.util.Locale;

/** Adım loguna "hangi model kullanıldı, ücretli API'ye para gitti mi" satırını yazar. */
final class LlmUsageText {
    private LlmUsageText() {
    }

    static String line(AgentGateway.Llm llm) {
        if (llm == null || llm.providers() == null || llm.providers().isEmpty()) return "";
        String text = "\nModel: " + String.join(" → ", llm.providers());
        if (!llm.paid()) return text + " (abonelik)";
        String cost = llm.costUsd() == null ? "maliyet bilinmiyor"
                : String.format(Locale.ROOT, "~$%.4f", llm.costUsd());
        return text + " — ÜCRETLİ API: " + llm.paidCalls() + " çağrı, " + cost;
    }
}
