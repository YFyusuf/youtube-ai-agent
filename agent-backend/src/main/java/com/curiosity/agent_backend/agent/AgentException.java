package com.curiosity.agent_backend.agent;

public class AgentException extends RuntimeException {
    public AgentException() {
        this(null);
    }

    public AgentException(Throwable cause) {
        this("Python agent isteği tamamlanamadı. Servis durumunu kontrol edip tekrar deneyin.", cause);
    }

    // Mesaj Spring tarafında sabittir; agent'ın ham hata gövdesi kullanıcıya taşınmaz
    protected AgentException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Abonelik modelleri cevap veremedi; ücretli API için kullanıcı onayı gerekiyor (HTTP 402). */
    public static class PaidApiApprovalRequired extends AgentException {
        public PaidApiApprovalRequired(Throwable cause) {
            super("Ücretsiz modeller (Claude/ChatGPT aboneliği, ücretsiz Gemini) cevap veremedi. "
                    + "Ücretli API kullanılmadı; devam etmek için onayın gerekiyor.", cause);
        }
    }

    /** Agent işi reddetti; sebep agent'ın kendi ürettiği, gösterilebilir mesajdır (HTTP 422). */
    public static class Rejected extends AgentException {
        public Rejected(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Hiçbir dil modeli cevap veremedi (HTTP 503). */
    public static class LlmUnavailable extends AgentException {
        public LlmUnavailable(Throwable cause) {
            super("Hiçbir dil modeli cevap veremedi. CLI girişlerini ve limitleri kontrol et; "
                    + "ayrıntı Python agent terminalinde.", cause);
        }
    }
}
