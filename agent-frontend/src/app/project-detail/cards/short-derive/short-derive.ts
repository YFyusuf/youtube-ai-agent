import { Component, effect, inject, input, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { ChannelResponse, ProjectResponse, ProjectService, ShortIdea } from '../../../services/project';
import { stepLabel } from '../../../shared/labels';

/**
 * Uzun videodan Short türetme: model senaryodan 3 an önerir, seçilen an kendi
 * Short projesi olur (senaryosu bu videodan yazılır). Türetilen Short'lar listelenir.
 */
@Component({
  selector: 'app-short-derive',
  imports: [RouterLink, FormsModule],
  templateUrl: './short-derive.html',
  styleUrl: './short-derive.scss'
})
export class ShortDerive {
  private projectService = inject(ProjectService);
  private router = inject(Router);

  projectId = input.required<number>();
  ready = input(false);        // senaryo yazıldı mı (fikir için kaynak gerekir)

  ideas = signal<ShortIdea[]>([]);
  shorts = signal<ProjectResponse[]>([]);
  busy = signal(false);
  creatingIndex = signal<number | null>(null);
  message = signal<{ text: string; error: boolean } | null>(null);
  // Short'un açılacağı kanal; null = bu videonun kanalı (ör. dizi kesiti TikTok/IG kanalına)
  channels = signal<ChannelResponse[]>([]);
  targetChannelId = signal<number | null>(null);

  constructor() {
    this.projectService.getChannels().subscribe({ next: list => this.channels.set(list), error: () => {} });
    effect(() => {
      const id = this.projectId();
      this.ideas.set([]);
      this.message.set(null);
      this.projectService.getShortIdeas(id).subscribe({ next: list => this.ideas.set(list), error: () => {} });
      this.projectService.getDerivedShorts(id).subscribe({ next: list => this.shorts.set(list), error: () => {} });
    });
  }

  generate(allowPaidApi = false): void {
    this.busy.set(true);
    this.message.set(null);
    this.projectService.generateShortIdeas(this.projectId(), allowPaidApi).subscribe({
      next: res => {
        this.busy.set(false);
        this.ideas.set(res.ideas);
        this.message.set({ text: `${res.ideas.length} fikir hazır.${res.llm ? ' ' + res.llm : ''}`, error: false });
      },
      error: (err: HttpErrorResponse) => {
        this.busy.set(false);
        // Abonelikler cevap veremedi: ücretli API sadece açık onayla, tek sefer
        if (err.status === 402 && !allowPaidApi) {
          if (confirm('Abonelik modelleri cevap veremedi. Fikirler ücretli API ile bir kez üretilsin mi? '
            + 'Hesabından ücret alınabilir.')) this.generate(true);
          else this.message.set({ text: 'Ücretli API kullanılmadı. Daha sonra tekrar deneyebilirsin.', error: true });
          return;
        }
        this.message.set({ text: err.error?.message ?? 'Fikir üretilemedi. Agent çalışıyor mu?', error: true });
      }
    });
  }

  create(idea: ShortIdea, index: number): void {
    this.creatingIndex.set(index);
    this.message.set(null);
    this.projectService.createShort(this.projectId(), idea, this.targetChannelId()).subscribe({
      next: created => this.router.navigate(['/projects', created.id]),
      error: (err: HttpErrorResponse) => {
        this.creatingIndex.set(null);
        this.message.set({ text: err.error?.message ?? 'Short oluşturulamadı.', error: true });
      }
    });
  }

  // Türetilen Short'un tek satırlık durumu
  shortStatus(p: ProjectResponse): string {
    if (p.archived) return 'Arşivde';
    if (p.youtubeUrl) return 'Yayında';
    if (p.currentStatus === 'FAILED') return `Hata: ${stepLabel(p.currentStep)}`;
    if (p.currentStatus === 'WAITING') return 'Seni bekliyor';
    return p.currentStep ? `Sırada: ${stepLabel(p.currentStep)}` : 'Tamamlandı';
  }
}
