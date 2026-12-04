package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

/**
 * Bölümün (ScriptPart) görsellerinden biri. Bölümün sesi boyunca görseller
 * orderIndex sırasıyla ekrana gelir (bölüm başına ScriptPartService.IMAGES_PER_PART).
 * Dosya adı: images/part-{bölüm}-{orderIndex}.jpg
 */
@Entity
@Getter
@Setter
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"part_id", "order_index"}))
public class PartImage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 1'den başlar; dosya adındaki sıra numarasıyla aynı
    @Column(name = "order_index", nullable = false)
    private int orderIndex;

    @Column(columnDefinition = "TEXT")
    private String prompt;

    // Kullanıcı elle yazdıysa VISUAL_PROMPTS tekrar çalışınca ezilmez
    private Boolean manualPrompt;

    private String file;

    // Hızlı kesim vuruşu: bu görselin ekranda olduğu metin (kurgu bu metnin ilk kelimesinde keser)
    @Column(columnDefinition = "TEXT")
    private String beatText;
    // AI (Flux, prompt) | STOCK (Pexels, query) | UPLOAD (kullanıcının görseli); null: AI
    private String source;
    private String query;
    private String stockId;     // Pexels fotoğraf no (aynı videoda tekrar kullanılmasın)
    private String credit;      // "Fotoğrafçı / Pexels" ya da "Kendi görselin"
    // Veo ile hareketlendirilmiş sessiz klip (kurguda görselin yerine oynar); görsel değişince silinir
    private String videoFile;
    private String videoModel;  // LITE | FAST
    // Dizi sahnesi: SPEECH (konuşma, karakter kartlarıyla klip) | AMBIENT (ortam klibi) | null (durağan görsel)
    private String motion;
    // Konuşma sahnesinde konuşanın etiketi; klipte sadece o konuşur, komuttaki diğerleri dinler
    private String speaker;

    // Görsel değişirse eski klip artık o görseli göstermez: klip düşer (arşiv önce dosyayı, sonra klibi taşır)
    public void setFile(String file) {
        if (!java.util.Objects.equals(this.file, file)) {
            this.videoFile = null;
            this.videoModel = null;
        }
        this.file = file;
    }

    public boolean isStock() {
        return "STOCK".equals(source);
    }

    public boolean isUpload() {
        return "UPLOAD".equals(source);
    }

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "part_id", nullable = false)
    private ScriptPart part;
}
