import { Component, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { NgTemplateOutlet } from '@angular/common';
import { ProjectDetailResponse, ProjectService } from '../../../services/project';

/**
 * Yayın kartı. WAITING'de iki yol: hemen paylaş (kopyala, indir, linki gir) ya da
 * stoğa ekle (paket Drive'daki stok klasörüne). Stoktaysa: yükleyince linki gir.
 * Yayınlandıysa: yayın linkleri.
 */
@Component({
  selector: 'app-publish-panel',
  imports: [FormsModule, NgTemplateOutlet],
  templateUrl: './publish-panel.html',
  styleUrl: './publish-panel.scss'
})
export class PublishPanel {
  private projectService = inject(ProjectService);

  project = input.required<ProjectDetailResponse>();
  waiting = input(false);            // adım kullanıcıyı bekliyor mu
  changed = output<ProjectDetailResponse>();

  youtubeUrl = '';
  instagramUrl = '';
  busy = signal(false);
  message = signal<string | null>(null);

  stocking = signal(false);

  // Stokta: paket Drive'da, video henüz yüklenmedi
  stocked(): boolean { return !!this.project().stockDir && !this.project().youtubeUrl; }

  addToStock(): void {
    this.message.set(null);
    this.stocking.set(true);
    this.projectService.addToStock(this.project().id).subscribe({
      next: (data) => { this.stocking.set(false); this.changed.emit(data); },
      error: (err) => { this.stocking.set(false); this.message.set(err?.error?.message ?? 'Stoğa eklenemedi.'); }
    });
  }

  videoDownloadUrl(): string { return this.projectService.finalVideoDownloadUrl(this.project().id); }
  thumbnailDownloadUrl(): string { return this.projectService.finalThumbnailDownloadUrl(this.project().id); }

  copy(text: string | undefined, label: string): void {
    if (!text) return;
    navigator.clipboard.writeText(text).then(
      () => this.message.set(`${label} kopyalandı.`),
      () => this.message.set(`${label} kopyalanamadı; metni elle seç.`));
  }

  markPublished(): void {
    this.message.set(null);
    this.busy.set(true);
    // Hata mesajı butonun yanında görünür (kullanıcı o an kartın başında)
    this.projectService.markPublished(this.project().id, this.youtubeUrl.trim(), this.instagramUrl.trim() || null)
      .subscribe({
        next: (data) => { this.busy.set(false); this.changed.emit(data); },
        error: (err) => { this.busy.set(false); this.message.set(err?.error?.message ?? 'Kaydedilemedi.'); }
      });
  }
}
