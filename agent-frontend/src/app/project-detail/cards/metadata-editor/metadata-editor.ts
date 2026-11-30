import { Component, effect, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ProjectDetailResponse, ProjectService } from '../../../services/project';

/** Metadata kartı: başlık adayını seç, başlık/açıklama/etiketleri düzelt. */
@Component({
  selector: 'app-metadata-editor',
  imports: [FormsModule],
  templateUrl: './metadata-editor.html',
  styleUrl: './metadata-editor.scss'
})
export class MetadataEditor {
  private projectService = inject(ProjectService);

  project = input.required<ProjectDetailResponse>();
  locked = input(false);
  changed = output<ProjectDetailResponse>();

  readonly TITLE_MAX = 100;
  readonly DESCRIPTION_MAX = 5000;
  readonly TAGS_MAX = 500;
  title = '';
  description = '';
  tags = '';                    // virgülle ayrılmış
  dirty = signal(false);        // kaydedilmemiş değişiklik varsa canlı yenileme üzerine yazmaz
  saving = signal(false);
  message = signal<string | null>(null);

  constructor() {
    // Sunucudaki metadata değişince formu güncelle (kullanıcı yazıyorsa dokunma)
    effect(() => {
      const meta = this.project().metadata;
      if (!meta || this.dirty()) return;
      this.title = meta.title;
      this.description = meta.description;
      this.tags = meta.tags.join(', ');
    });
  }

  tagList(): string[] {
    return this.tags.split(',').map(t => t.trim()).filter(t => t.length > 0);
  }
  tagsLength(): number { return this.tagList().join(',').length; }

  pickTitle(option: string): void {
    this.title = option;
    this.dirty.set(true);
  }

  save(): void {
    this.saving.set(true);
    this.message.set(null);
    this.projectService.updateMetadata(this.project().id, this.title, this.description, this.tagList()).subscribe({
      next: (data) => {
        this.dirty.set(false);
        this.saving.set(false);
        this.message.set('Kaydedildi.');
        this.changed.emit(data);
      },
      error: (err) => {
        this.saving.set(false);
        this.message.set(err?.error?.message ?? 'Kaydedilemedi.');
      }
    });
  }
}
