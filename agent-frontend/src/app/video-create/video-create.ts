import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ChannelResponse, ProjectService, SeriesResponse, VideoFormat } from '../services/project';
import { CONTENT_TYPE_LABELS } from '../shared/labels';

/** Tek tıkla seçilen üretim modu: kanal + format (kanalın türü ve profili gerisini belirler). */
export interface ModeCard {
  key: string;
  channelId: number;
  format: VideoFormat;
  title: string;
  detail: string;
  icon: string;
}

// Son seçilen mod hatırlanır: bir sonraki videoda tekrar seçmek gerekmesin
const LAST_MODE = 'video-create.last-mode';

export function modeCards(channels: ChannelResponse[]): ModeCard[] {
  return channels.flatMap(c => (['LONG', 'SHORT'] as VideoFormat[]).map(format => ({
    key: `${c.id}-${format}`,
    channelId: c.id,
    format,
    title: c.name,
    detail: `${CONTENT_TYPE_LABELS[c.contentType] ?? c.contentType} · `
      + (format === 'LONG' ? (c.contentType === 'SERIES' ? 'Bölüm (16:9)' : 'Uzun video (16:9)') : 'Short / Reels (9:16)'),
    icon: format === 'LONG' ? 'ti-movie' : 'ti-device-mobile',
  })));
}

@Component({
  selector: 'app-video-create',
  imports: [FormsModule, RouterLink],
  templateUrl: './video-create.html',
  styleUrl: './video-create.scss'
})
export class VideoCreate implements OnInit {
  private projectService = inject(ProjectService);
  private router = inject(Router);

  topicValue = '';
  folderValue = '';
  channels = signal<ChannelResponse[]>([]);
  cards = computed(() => modeCards(this.channels()));
  selected = signal<string | null>(null);
  // Dizi kanalı seçiliyse: hangi dizinin bölümü (null = diziye bağlı değil)
  allSeries = signal<SeriesResponse[]>([]);
  seriesId = signal<number | null>(null);
  selectedCard = computed(() => this.cards().find(c => c.key === this.selected()) ?? null);
  isSeriesChannel = computed(() => {
    const card = this.selectedCard();
    return !!card && this.channels().find(c => c.id === card.channelId)?.contentType === 'SERIES';
  });
  channelSeries = computed(() => this.allSeries().filter(s => s.channelId === this.selectedCard()?.channelId));
  submitting = signal(false);
  error = signal<string | null>(null);

  ngOnInit(): void {
    // Kanal listesi gelmezse form yine çalışır; backend varsayılan kanalı (uzun video) kullanır
    this.projectService.getChannels().subscribe({
      next: (list) => {
        this.channels.set(list);
        let last: string | null = null;
        try { last = localStorage.getItem(LAST_MODE); } catch { /* yoksa ilk kart */ }
        const cards = this.cards();
        this.selected.set(cards.some(c => c.key === last) ? last : cards[0]?.key ?? null);
        this.pickDefaultSeries();
      },
      error: (err) => console.error(err)
    });
    this.projectService.getSeries().subscribe({
      next: list => { this.allSeries.set(list); this.pickDefaultSeries(); },
      error: () => {}
    });
  }

  select(card: ModeCard): void {
    this.selected.set(card.key);
    try { localStorage.setItem(LAST_MODE, card.key); } catch { /* hatırlanmazsa sorun değil */ }
    this.pickDefaultSeries();
  }

  // Dizi kanalında (uzun ya da dikey bölüm) kanalın ilk dizisi önerilir; "Diziye bağlı değil" elle seçilir
  private pickDefaultSeries(): void {
    this.seriesId.set(this.isSeriesChannel() ? this.channelSeries()[0]?.id ?? null : null);
  }

  nextEpisode(): number | null {
    const s = this.allSeries().find(x => x.id === this.seriesId());
    return s ? s.episodeCount + 1 : null;
  }

  create(): void {
    const value = this.topicValue.trim();
    if (!value) {
      this.error.set('Lütfen bir konu gir.');
      return;
    }
    const card = this.selectedCard();

    this.submitting.set(true);
    this.error.set(null);

    this.projectService.createProject(value, this.folderValue.trim(), card?.channelId ?? null,
      card?.format ?? 'LONG', this.isSeriesChannel() ? this.seriesId() : null).subscribe({
      next: (project) => {
        this.router.navigate(['/projects', project.id]);
      },
      error: (err) => {
        // Backend sebebi yazdıysa onu göster; yoksa (bağlantı yok) genel mesaj
        this.error.set(err?.error?.message ?? 'Proje oluşturulamadı. Backend çalışıyor mu?');
        this.submitting.set(false);
        console.error(err);
      }
    });
  }
}
