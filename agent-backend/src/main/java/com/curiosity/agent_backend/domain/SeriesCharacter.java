package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * Dizi karakteri. tag senaryodaki replik etiketidir ([MIRA]: ...), addan üretilir ve dizide tekildir.
 * Görsel ve ses kartları (3B/3C) onaylanınca dolar; sonraki bölümler hep bunları referans alır.
 * Dizi id olarak tutulur (ilişki değil): handler'lar işlem dışında çalışabiliyor.
 */
@Entity
@Getter
@Setter
public class SeriesCharacter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long seriesId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String tag;

    // Görünüş (görsel üretimi için, İngilizce)
    @Column(columnDefinition = "TEXT")
    private String appearance;

    // Kişilik ve konuşma tarzı (senaryo yazarı için)
    @Column(columnDefinition = "TEXT")
    private String personality;

    // Ses tarifi (ör. "old man, raspy, slow"); ses kartı bundan üretilir
    @Column(columnDefinition = "TEXT")
    private String voiceDescription;

    // Onaylı karakter görseli ve sesi (3B/3C); null = henüz yok
    private String imageFile;
    private String voiceFile;

    private int orderIndex;
}
