import { Component, computed, inject, OnDestroy, OnInit, signal } from '@angular/core';
import { RouterLink, ActivatedRoute, Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { ProjectService, ProjectDetailResponse, PipelineMode, StepResponse } from '../services/project';
import { RenderPreview } from './cards/render-preview/render-preview';
import { MetadataEditor } from './cards/metadata-editor/metadata-editor';
import { ThumbnailPicker } from './cards/thumbnail-picker/thumbnail-picker';
import { MusicPicker } from './cards/music-picker/music-picker';
import { PublishPanel } from './cards/publish-panel/publish-panel';
import { PartList, PartView } from './cards/part-list/part-list';
import { ShortDerive } from './cards/short-derive/short-derive';
import { STATUS_LABELS, stepLabel } from '../shared/labels';

const POLL_MS = 2000;

/**
 * Proje sayfası: motor kontrolleri (mod, tek ana buton, durum şeridi), adım
 * kartları ve canlı takip. Kartlara özel ekranlar ./cards altındaki bileşenlerde.
 */
@Component({
  selector: 'app-project-detail',
  imports: [RouterLink, FormsModule, RenderPreview, MetadataEditor, ThumbnailPicker, MusicPicker, PublishPanel, PartList, ShortDerive],
  templateUrl: './project-detail.html',
  styleUrl: './project-detail.scss'
})
export class ProjectDetail implements OnInit, OnDestroy {
  private projectService = inject(ProjectService);
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  // Elle çalıştırılan adımın hatası o adımın kartında görünür (sayfanın tepesinde kaybolmasın)
  stepError = signal<{ stepId: number; message: string } | null>(null);
  deleting = signal(false);

  project = signal<ProjectDetailResponse | null>(null);
  loading = signal(true);
  error = signal<string | null>(null);
  runningStepId = signal<number | null>(null);
  actionBusy = signal(false);
  // Adım durumları değişince part listesi kendini yeniden yükler
  partsVersion = signal('');
  // Açık "Sesler / Sahne komutları / Görseller" kutuları (adım id); kapalıyken liste yüklenmez
  openMedia = signal<ReadonlySet<number>>(new Set());

  projectId!: number;
  private pollTimer?: ReturnType<typeof setInterval>;

  ngOnInit(): void {
    // Aynı sayfa başka projeye geçebilir (Short <-> kaynak uzun video): id değişince baştan yükle
    this.route.paramMap.subscribe(params => {
      const id = Number(params.get('id'));
      if (id === this.projectId) return;
      this.projectId = id;
      this.project.set(null);
      this.error.set(null);
      this.loading.set(true);
      this.loadProject();
    });
    // Canlı takip: motor arka planda çalışırken durumu periyodik sor
    this.pollTimer = setInterval(() => this.refresh(), POLL_MS);
  }

  ngOnDestroy(): void {
    clearInterval(this.pollTimer);
  }

  // Üretilen medya kendi adımında: seslendirme -> sesler, görsel komutları -> komutlar, görseller -> görseller
  mediaView(type: string): PartView | null {
    return type === 'VOICE' ? 'voice' : type === 'VISUAL_PROMPTS' ? 'prompts' : type === 'IMAGES' ? 'images' : null;
  }

  mediaTitle(view: PartView): string {
    return view === 'voice' ? 'Bölüm sesleri' : view === 'prompts' ? 'Sahne komutları' : 'Görseller ve klipler';
  }

  toggleMedia(stepId: number, event: Event): void {
    const open = (event.target as HTMLDetailsElement).open;
    this.openMedia.update(set => {
      const next = new Set(set);
      if (open) next.add(stepId); else next.delete(stepId);
      return next;
    });
  }

  folderValue = '';
  savingFolder = signal(false);

  loadProject(): void {
    this.projectService.getProject(this.projectId).subscribe({
      next: (data) => {
        this.apply(data);
        this.folderValue = data.folderName ?? '';
        this.loading.set(false);
      },
      error: (err) => {
        this.error.set('Proje yüklenemedi.');
        this.loading.set(false);
        console.error(err);
      }
    });
  }

  // Sessiz yenileme (polling); hata olursa bir sonraki turda tekrar dener
  refresh(): void {
    if (this.loading()) return;
    this.projectService.getProject(this.projectId).subscribe({
      next: (data) => { if (data.id === this.projectId) this.apply(data); },
      error: () => {}
    });
  }

  // Kart bileşenleri de güncel projeyi buraya bildirir
  apply(data: ProjectDetailResponse): void {
    this.project.set(data);
    this.partsVersion.set(data.steps.map(s => s.status + (s.finishedAt ?? '')).join('|'));
  }

  // ---- Motor kontrolleri ----

  stepLabel(type: string): string { return stepLabel(type); }
  statusLabel(status: string): string { return STATUS_LABELS[status] ?? status; }

  // Motor çalışırken düzenleme ve elle adım çalıştırma kilitli
  locked = computed(() => this.project()?.runState === 'ACTIVE');

  // Short türetmek için uzun videonun senaryosu yazılmış olmalı
  scriptReady = computed(() => this.project()?.steps.some(s => s.type === 'SCRIPT' && s.status === 'DONE') ?? false);

  // Durumu tek cümleyle anlatan şerit
  banner = computed(() => {
    const p = this.project();
    if (!p) return null;
    const next = p.steps.find(s => s.status !== 'DONE' && s.status !== 'SKIPPED');
    const running = p.steps.find(s => s.status === 'RUNNING');
    switch (p.runState) {
      case 'ACTIVE':
        return {
          tone: 'info', text: p.stopRequested
            ? 'Durduruluyor: çalışan adım bitince duracak.'
            : `Çalışıyor: ${this.stepLabel((running ?? next)?.type ?? '')}`
        };
      case 'AWAITING_APPROVAL':
        return {
          tone: 'wait',
          text: `Onay bekliyor. Çıktıları kontrol et, istersen düzenle. Sıradaki adım: ${this.stepLabel(next?.type ?? '')}.`
        };
      case 'AWAITING_PAID_APPROVAL':
        return {
          tone: 'warn',
          text: 'Abonelik modelleri cevap veremedi. Ücretli API kullanılmadı; devam etmek için onayın gerekiyor.'
        };
      default:
        if (!next) return { tone: 'done', text: 'Tüm adımlar tamamlandı.' };
        if (p.steps.some(s => s.type === 'RENDER' && s.status === 'WAITING'))
          return { tone: 'wait', text: 'Kurgu fon müziği seçimini bekliyor. Kurgu kartındaki Müzik bölümünden dinleyip seç ya da müziksiz devam et.' };
        if (p.steps.some(s => s.status === 'WAITING'))
          return { tone: 'wait', text: "Yayın paketi hazır. Videoyu YouTube'a yükle, linkini Yayın kartına gir." };
        if (p.steps.some(s => s.status === 'FAILED'))
          return { tone: 'error', text: 'Bir adım hata verdi. Sebebi adım kartında; düzeltip "Yeniden dene" diyebilirsin.' };
        return null;
    }
  });

  // Boştayken ana butonun yazısı
  startLabel = computed(() => {
    const steps = this.project()?.steps ?? [];
    if (steps.some(s => s.status === 'FAILED')) return 'Yeniden dene';
    return steps.some(s => s.status === 'DONE') ? 'Devam et' : 'Başlat';
  });

  allDone = computed(() => (this.project()?.steps ?? [])
    .every(s => s.status === 'DONE' || s.status === 'SKIPPED'));

  // Bir adım kullanıcıdan iş bekliyor (ör. yayın linki): ana buton gizlenir
  waitingForUser = computed(() => (this.project()?.steps ?? []).some(s => s.status === 'WAITING'));

  start(): void { this.act(this.projectService.startPipeline(this.projectId)); }
  approve(): void { this.act(this.projectService.approve(this.projectId)); }
  stop(): void { this.act(this.projectService.stopPipeline(this.projectId)); }

  approvePaid(): void {
    // Para harcayan tek buton: açıkça sor
    if (!confirm('Bu adım ücretli API ile bir kez çalışacak ve hesabından ücret alınabilir. Devam edilsin mi?')) return;
    this.act(this.projectService.approvePaid(this.projectId));
  }

  setMode(mode: PipelineMode): void {
    if (this.project()?.mode === mode) return;
    this.act(this.projectService.setMode(this.projectId, mode));
  }

  private act(request: Observable<ProjectDetailResponse>): void {
    this.actionBusy.set(true);
    this.error.set(null);
    request.subscribe({
      next: (data) => { this.apply(data); this.actionBusy.set(false); },
      error: (err) => {
        this.error.set(err?.error?.message ?? 'İşlem yapılamadı. Backend çalışıyor mu?');
        this.actionBusy.set(false);
        this.refresh();
      }
    });
  }

  duration(step: StepResponse): string | null {
    if (!step.startedAt) return null;
    const end = step.finishedAt ? new Date(step.finishedAt).getTime() : Date.now();
    const seconds = Math.max(0, Math.round((end - new Date(step.startedAt).getTime()) / 1000));
    return seconds < 60 ? `${seconds} sn` : `${Math.floor(seconds / 60)} dk ${seconds % 60} sn`;
  }

  // Elle tek adım (müdahale): motor boştayken; ön koşul eksikse backend sebebini söyler
  runStep(stepId: number): void {
    this.runningStepId.set(stepId);
    this.error.set(null);
    this.stepError.set(null);
    this.projectService.runStep(stepId).subscribe({
      next: () => {
        this.runningStepId.set(null);
        this.refresh();
      },
      error: (err) => {
        this.runningStepId.set(null);
        this.stepError.set({ stepId, message: err?.error?.message ?? 'Adım çalıştırılamadı. Backend ve Python agent çalışıyor mu?' });
        this.refresh();
      }
    });
  }

  // Geri alınamaz: tarayıcı onayı ister. Drive arşivi ve stok silinmez
  deleteProject(): void {
    const p = this.project();
    if (!p) return;
    const ok = confirm(`"${p.topic}" videosu silinsin mi?

Senaryo, sesler, görseller, klipler ve bilgisayardaki klasörü `
      + `(${p.directory}) kalıcı olarak silinir. Geri alınamaz.
Drive arşivi ve stok klasörü silinmez.`);
    if (!ok) return;
    this.deleting.set(true);
    this.error.set(null);
    this.projectService.deleteProject(p.id).subscribe({
      next: () => this.router.navigate(['/videos']),
      error: (err) => {
        this.deleting.set(false);
        this.error.set(err?.error?.message ?? 'Video silinemedi.');
      }
    });
  }

  saveFolder(): void {
    const value = this.folderValue.trim();
    if (!value) {
      this.error.set('Klasör adı boş olamaz.');
      return;
    }
    this.savingFolder.set(true);
    this.error.set(null);
    this.projectService.updateFolder(this.projectId, value).subscribe({
      next: (data) => {
        this.apply(data);
        this.folderValue = data.folderName ?? '';
        this.savingFolder.set(false);
      },
      error: (err) => {
        this.error.set(err?.error?.message ?? 'Klasör adı kaydedilemedi.');
        this.savingFolder.set(false);
        console.error(err);
      }
    });
  }
}
