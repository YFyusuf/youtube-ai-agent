package com.curiosity.agent_backend.dto;

/**
 * Tek görselin komutu. Belgesel düzende sadece prompt (boşsa VISUAL_PROMPTS yeniden yazar).
 * Hızlı kesim vuruşunda source (AI | STOCK) + prompt ya da query gelir.
 */
public record UpdateImagePromptRequest(String prompt, String source, String query) {
}
