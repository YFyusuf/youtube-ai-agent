package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * Senaryonun bölümü: bir ses dosyası (audio/part-01.wav, ~2 dk) + sırayla gösterilen
 * görseller (PartImage, bölüm başına 5). orderIndex 1'den başlar, dosya adlarıyla hizalı.
 */
@Entity
@Getter
@Setter
public class ScriptPart {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private int orderIndex;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String text;

    private String audioFile;

    // Gerilim anları (JSON): [{"sentence":3,"sound":"impact","pause":1.6,"time":41.2}].
    // null = henüz planlanmadı (VOICE planlar), "[]" = bu bölümde an yok. time null: ses bu anlarla üretilmedi.
    @Column(columnDefinition = "TEXT")
    private String cues;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "project_id", nullable = false)
    private VideoProject project;
}
