package com.curiosity.agent_backend.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Getter
@Setter
public class VideoProject {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // TEXT: dizi bölümünde konu, bölümün olay özetidir (255 karakteri rahatça aşar)
    @Column(nullable = false, columnDefinition = "TEXT")
    private String topic;

    // Klasör slug'ı; tam yol: projects/{kanal}/{format}/{tarih}_{folderName}
    private String folderName;

    // Eski kayıtlarda boş olabilir; açılışta StudioDataInitializer doldurur
    @ManyToOne
    private Channel channel;

    @Enumerated(EnumType.STRING)
    private VideoFormat format;

    // Eski kayıtlarda boş gelebilir; StudioDataInitializer doldurur
    @Enumerated(EnumType.STRING)
    private PipelineMode mode = PipelineMode.HYBRID;

    @Enumerated(EnumType.STRING)
    private RunState runState = RunState.IDLE;

    // THUMBNAIL adayları (satır satır dosya yolu) ve seçilenin sırası (1'den başlar)
    @Column(columnDefinition = "TEXT")
    private String thumbnailFiles;

    private Integer thumbnailSelected;

    // Yayın bilgisi: kullanıcı videoyu yükleyince girer (PUBLISH adımını bitirir)
    private String youtubeUrl;
    private String instagramUrl;
    private Instant publishedAt;

    // Stok: paylaşıma hazır paket Drive'daki stok klasörüne kopyalandı, video henüz yüklenmedi.
    // Link girilince stok kopyası silinir ve alan boşalır.
    private String stockDir;
    private Instant stockedAt;

    // ARCHIVE: Drive'daki klasör (doluysa yerel kopya silinmiştir)
    private String archiveDir;
    private Instant archivedAt;

    // Uzun videodan türetilen Short: kaynak proje, seçilen an ve önerilen kanca.
    // SCRIPT adımı bunlarla kaynaktan yazar. Id tutulur (ilişki değil): handler'lar
    // işlem dışında çalışabiliyor, lazy ilişki orada patlardı.
    private Long sourceProjectId;
    @Column(columnDefinition = "TEXT")
    private String shortAngle;
    @Column(columnDefinition = "TEXT")
    private String shortHook;

    // Dizi bölümü: hangi dizinin kaçıncı bölümü (dizi dışı projede null). Id tutulur (bkz. sourceProjectId)
    private Long seriesId;
    private Integer episodeNumber;

    // Uzun projeden önerilen Short fikirleri (JSON); sayfa yenilenince kaybolmasın diye saklanır
    @Column(columnDefinition = "TEXT")
    private String shortIdeas;

    // Fon müziği seçimi: null = henüz seçilmedi (RENDER bekler), "NONE" = müziksiz,
    // aksi hâlde assets/library/music içindeki dosya adı. Kullanıcı onaylamadan müzik eklenmez.
    private String musicChoice;

    // METADATA adımının çıktısı; kullanıcı arayüzden düzenleyebilir
    @Embedded
    private VideoMetadata metadata;

    // "Durdur" istendi: çalışan adım bitince motor durur.
    // Boolean (nullable): mevcut satırlar varken NOT NULL kolon eklenemez
    private Boolean stopRequested = false;

    public boolean isStopRequested() {
        return Boolean.TRUE.equals(stopRequested);
    }

    @Column(columnDefinition = "TEXT")
    private String rawScript;

    @Column(columnDefinition = "TEXT")
    private String finalScript;

    // Null for existing projects; their persisted split status supplies the initial value.
    private Boolean currentSplit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private StepStatus overallStatus = StepStatus.PENDING;

    private Instant createdAt;

    @OneToMany(
        mappedBy = "project",
        cascade = CascadeType.ALL,
        orphanRemoval = true
    )
    @OrderBy("orderIndex ASC")
    private List<PipelineStep> steps = new ArrayList<>();

    @PrePersist
    public void onCreate() {
        this.createdAt = Instant.now();
    }

    public void addStep(PipelineStep step) {
        step.setProject(this);
        this.steps.add(step);
    }
}
