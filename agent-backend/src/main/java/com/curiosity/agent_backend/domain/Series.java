package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Kurgu dizisi: Dizi türündeki bir kanala ait, bölümleri (VideoProject) ve karakterleri
 * (SeriesCharacter) olan hikâye. premise senaryo yazarına giden dünya/hikâye özetidir (İngilizce).
 */
@Entity
@Getter
@Setter
public class Series {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Channel channel;

    @Column(nullable = false)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String premise;

    // Senaryoda konuşmaların en fazla yüzdesi (null = agent varsayılanı %35). Konuşma ağırlıklı
    // sezonlar (ör. finali baştan sona diyalog olan dizi) yükseltir.
    private Integer dialogueShare;

    private Instant createdAt;

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
