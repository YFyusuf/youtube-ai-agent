import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { LegacyVideo, ProjectResponse, ProjectService } from '../services/project';
import { stepLabel } from '../shared/labels';

type StatusKey = 'production' | 'waiting' | 'stocked' | 'failed' | 'published' | 'archived' | 'legacy';

/** Galeri kartı: sistemdeki proje ya da sisteme gelmeden önceki arşiv videosu. */
interface GalleryItem {
  key: string;
  title: string;
  subtitle: string | null;
  channel: string;
  format: 'LONG' | 'SHORT';
  status: StatusKey;
  statusText: string;
  date: string;
  cover: string | null;
  projectId?: number;
  legacy?: LegacyVideo;
}

const STATUS_FILTERS: { key: StatusKey | 'all'; label: string }[] = [
  { key: 'all', label: 'Tümü' },
  { key: 'production', label: 'Üretimde' },
  { key: 'waiting', label: 'Seni bekliyor' },
  { key: 'stocked', label: 'Stokta' },
  { key: 'failed', label: 'Hata' },
  { key: 'published', label: 'Yayında' },
  { key: 'archived', label: 'Arşivde' },
  { key: 'legacy', label: 'Eski arşiv' },
];

/** Videolar galerisi: tüm projeler + eski arşiv, filtre ve arama ile. */
@Component({
  selector: 'app-home',
  imports: [RouterLink, FormsModule],
  templateUrl: './home.html',
  styleUrl: './home.scss'
})
export class Home implements OnInit {
  private projectService = inject(ProjectService);

  projects = signal<ProjectResponse[]>([]);
  legacy = signal<LegacyVideo[]>([]);
  loading = signal(true);
  error = signal<string | null>(null);
  legacyError = signal(false);

  // Filtreler
  readonly statusFilters = STATUS_FILTERS;
  search = signal('');
  channel = signal('all');
  format = signal<'all' | 'LONG' | 'SHORT'>('all');
  status = signal<StatusKey | 'all'>('all');

  brokenCovers = signal<Set<string>>(new Set());
  playing = signal<GalleryItem | null>(null);   // eski arşiv videosu için oynatıcı penceresi

  ngOnInit(): void {
    this.projectService.getAllProjects().subscribe({
      next: (data) => { this.projects.set(data); this.loading.set(false); },
      error: (err) => {
        this.error.set('Projeler yüklenemedi. Backend çalışıyor mu?');
        this.loading.set(false);
        console.error(err);
      }
    });
    // Eski arşiv Drive'dan okunur; gelmezse galeri yine çalışır
    this.projectService.getLegacyVideos().subscribe({
      next: (data) => this.legacy.set(data),
      error: () => this.legacyError.set(true)
    });
  }

  items = computed<GalleryItem[]>(() => [
    ...this.projects().map(p => this.fromProject(p)),
    ...this.legacy().map(v => this.fromLegacy(v)),
  ]);

  channels = computed(() => [...new Set(this.items().map(i => i.channel))].sort());

  filtered = computed(() => {
    const q = this.search().trim().toLocaleLowerCase('tr');
    return this.items().filter(i =>
      (this.channel() === 'all' || i.channel === this.channel())
      && (this.format() === 'all' || i.format === this.format())
      && (this.status() === 'all' || i.status === this.status())
      && (!q || i.title.toLocaleLowerCase('tr').includes(q) || (i.subtitle ?? '').toLocaleLowerCase('tr').includes(q)));
  });

  counts = computed(() => {
    const counts: Record<string, number> = { all: this.items().length };
    for (const i of this.items()) counts[i.status] = (counts[i.status] ?? 0) + 1;
    return counts;
  });

  private fromProject(p: ProjectResponse): GalleryItem {
    const [status, statusText] = this.projectStatus(p);
    return {
      key: `p${p.id}`, title: p.title ?? p.topic, subtitle: p.title ? p.topic : null,
      channel: p.channelName ?? 'Kanal yok', format: p.format ?? 'LONG',
      status, statusText, date: p.createdAt, cover: this.projectService.coverUrl(p.id), projectId: p.id,
    };
  }

  private fromLegacy(v: LegacyVideo): GalleryItem {
    return {
      key: `l${v.id}`, title: v.title, subtitle: null,
      channel: this.prettyChannel(v.channel), format: v.format === 'shorts' ? 'SHORT' : 'LONG',
      status: 'legacy', statusText: 'Eski arşiv', date: v.date,
      cover: v.hasThumbnail ? this.projectService.legacyFileUrl(v.id, 'thumbnail') : null, legacy: v,
    };
  }

  // Projenin galerideki durumu: tek kelimeyle nerede olduğu
  private projectStatus(p: ProjectResponse): [StatusKey, string] {
    // Stoktaki video arşive de taşınır; yüklenene kadar "Stokta" görünür
    if (p.stocked && !p.youtubeUrl) return ['stocked', 'Stokta'];
    if (p.archived) return ['archived', 'Arşivde'];
    if (p.youtubeUrl) return ['published', 'Yayında'];
    if (p.currentStatus === 'FAILED') return ['failed', `Hata: ${stepLabel(p.currentStep)}`];
    if (p.currentStatus === 'WAITING') return ['waiting', 'Seni bekliyor'];
    if (p.runState === 'AWAITING_APPROVAL' || p.runState === 'AWAITING_PAID_APPROVAL') return ['waiting', 'Onay bekliyor'];
    if (p.runState === 'ACTIVE') return ['production', `Çalışıyor: ${stepLabel(p.currentStep)}`];
    return ['production', p.currentStep ? `Sırada: ${stepLabel(p.currentStep)}` : 'Üretimde'];
  }

  // curiosity-of-things -> Curiosity of Things
  private prettyChannel(slug: string): string {
    return this.projects().find(p => p.channelName && p.channelName.toLowerCase().replace(/ /g, '-') === slug)?.channelName
      ?? slug.split('-').map((w, i) => i === 0 || w.length > 2 ? w[0].toUpperCase() + w.slice(1) : w).join(' ');
  }

  coverFailed(item: GalleryItem): void {
    this.brokenCovers.update(set => new Set(set).add(item.key));
  }

  open(item: GalleryItem): void {
    if (item.legacy?.hasVideo) this.playing.set(item);
  }

  legacyVideoUrl(item: GalleryItem): string {
    return this.projectService.legacyFileUrl(item.legacy!.id, 'video');
  }
}
