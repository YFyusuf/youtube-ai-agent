import { Component, computed, inject, input, output, signal } from '@angular/core';
import { ProjectDetailResponse, ProjectService } from '../../../services/project';

/** Kapak kartı: 3 aday, tıklanan seçilir (final/thumbnail.jpg olur). */
@Component({
  selector: 'app-thumbnail-picker',
  templateUrl: './thumbnail-picker.html',
  styleUrl: './thumbnail-picker.scss'
})
export class ThumbnailPicker {
  private projectService = inject(ProjectService);

  project = input.required<ProjectDetailResponse>();
  version = input<string | null>(null);   // yeniden üretim sonrası önbelleği kırmak için
  locked = input(false);
  changed = output<ProjectDetailResponse>();

  busy = signal(false);
  message = signal<string | null>(null);
  indexes = computed(() => Array.from({ length: this.project().thumbnailCount }, (_, i) => i + 1));

  url(index: number): string {
    return this.projectService.thumbnailUrl(this.project().id, index, this.version());
  }

  select(index: number): void {
    if (this.project().thumbnailSelected === index) return;
    this.busy.set(true);
    this.message.set(null);
    this.projectService.selectThumbnail(this.project().id, index).subscribe({
      next: (data) => { this.busy.set(false); this.changed.emit(data); },
      error: (err) => { this.busy.set(false); this.message.set(err?.error?.message ?? 'Seçilemedi.'); }
    });
  }
}
