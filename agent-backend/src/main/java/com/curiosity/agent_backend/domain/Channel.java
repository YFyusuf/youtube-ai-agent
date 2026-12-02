package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * İçerik markası (ör. curiosity-of-things). Dosya yolunun ilk seviyesini ve
 * seslendirmede kullanılacak referans sesi belirler.
 */
@Entity
@Getter
@Setter
public class Channel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Klasör adı olarak kullanılır: küçük harf, ASCII, tire
    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String name;

    // assets/voices altındaki dosya adı (ör. curiosity-narrator.wav)
    @Column(nullable = false)
    private String voiceFile;

    // Seslendirme motoru; null = VoiceEngine.DEFAULT (Qwen3-TTS)
    @Enumerated(EnumType.STRING)
    private VoiceEngine voiceEngine;

    // İçerik türü; null = ContentType.DEFAULT (belgesel)
    @Enumerated(EnumType.STRING)
    private ContentType contentType;

    // Kanal profili: üretim talimatlarının kanala özel kısımları. Boş alan agent'taki
    // varsayılanı (Curiosity of Things) alır; bkz. agent-python/channel_profile.py
    @Column(columnDefinition = "TEXT")
    private String description;     // konu, kitle, sunum
    @Column(columnDefinition = "TEXT")
    private String tone;            // senaryo yazarının ton/yapı kuralları
    @Column(columnDefinition = "TEXT")
    private String review;          // editörün kanal kimliği
    @Column(columnDefinition = "TEXT")
    private String visualRules;     // görsel yönetmenin kuralları
    @Column(columnDefinition = "TEXT")
    private String visualStyle;     // her görselin sonuna eklenen stil
    @Column(columnDefinition = "TEXT")
    private String thumbnailStyle;  // kapak tarzı
    // Senaryo ve açıklama soruyla biter, düz kapanış/CTA yasak (null: açık, Curiosity kimliği)
    private Boolean questionEnding;
    // Short'ların kurgu stili: DOCUMENTARY (bölüm başına 5 görsel, yumuşak geçiş) ya da
    // FAST (2-3 sn'lik vuruşlar, yapay + gerçek görsel, kelimeye oturan sert kesme). null: DOCUMENTARY
    private String editStyle;

    /** Seçilmediyse varsayılan motor. */
    public VoiceEngine effectiveVoiceEngine() {
        return voiceEngine == null ? VoiceEngine.DEFAULT : voiceEngine;
    }

    public ContentType effectiveContentType() {
        return contentType == null ? ContentType.DEFAULT : contentType;
    }

    public boolean isFastEdit() {
        return "FAST".equals(editStyle);
    }
}
