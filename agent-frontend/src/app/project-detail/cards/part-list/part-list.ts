import { Component, effect, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { PartImage, PartResponse, ProjectService } from '../../../services/project';

/**
 * Bölümler: metin + ses (~2 dk) + sesi boyunca sırayla gösterilen 5 görsel.
 * Metni ya da tek bir görselin komutunu düzenleyip sadece onu yeniden üretebilirsin.
 */
@Component({
  selector: 'app-part-list',
  imports: [FormsModule],
  templateUrl: './part-list.html',
  styleUrl: './part-list.scss'
})
export class PartList {
  private projectService = inject(ProjectService);

  projectId = input.required<number>();
  version = input('');           // adım durumları değişince değişir -> bölümler yeniden yüklenir
  locked = input(false);
  changed = output<void>();      // bölüm değişti: üst sayfa adım durumlarını tazelesin

  parts = signal<PartResponse[]>([]);
  // Aynı anda tek işlem: "p12-save", "p12-tts", "i55-save", "i55-gen"
  busy = signal<string | null>(null);
  message = signal<string | null>(null);

  constructor() {
    effect(() => {
      this.version();
      this.load(this.projectId());
    });
  }

  private load(projectId: number): void {
    this.projectService.getParts(projectId).subscribe({
      next: (data) => this.parts.set(data),
      error: (err) => console.error(err)
    });
  }

  audioUrl(part: PartResponse): string { return this.projectService.partAudioUrl(part.id, part.audioFile); }
  imageUrl(image: PartImage): string { return this.projectService.partImageUrl(image.id, image.file); }

  saveText(part: PartResponse): void {
    this.run(`p${part.id}-save`, this.projectService.updatePart(part.id, part.text),
      data => this.replacePart(data), `Bölüm ${part.orderIndex} kaydedildi.`, 'Bölüm kaydedilemedi.');
  }

  regenAudio(part: PartResponse): void {
    this.run(`p${part.id}-tts`, this.projectService.regeneratePartAudio(part.id),
      data => this.replacePart(data), `Bölüm ${part.orderIndex} sesi yeniden üretildi.`,
      'Ses üretilemedi. Python agent ayakta mı?');
  }

  // Kaynak etiketi: vuruşlarda yapay/Pexels/senin; belgesel görselinde elle yazıldıysa "elle"
  sourceLabel(image: PartImage): string {
    if (image.source === 'STOCK') return 'Pexels';
    if (image.source === 'UPLOAD') return 'senin';
    return image.beatText ? 'yapay' : image.manualPrompt ? 'elle' : '';
  }

  upload(part: PartResponse, image: PartImage, event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    this.run(`i${image.id}-up`, this.projectService.uploadImage(image.id, file),
      data => this.replaceImage(part, data), `Bölüm ${part.orderIndex} görsel ${image.orderIndex}: kendi görselin yüklendi.`,
      'Görsel yüklenemedi.');
  }

  savePrompt(part: PartResponse, image: PartImage): void {
    const request = image.beatText && image.source !== 'UPLOAD'
      ? this.projectService.updateBeatImage(image.id, image.source as 'AI' | 'STOCK', image.prompt, image.query)
      : this.projectService.updateImagePrompt(image.id, image.prompt);
    this.run(`i${image.id}-save`, request,
      data => this.replaceImage(part, data), `Bölüm ${part.orderIndex} görsel ${image.orderIndex} komutu kaydedildi.`,
      'Komut kaydedilemedi.');
  }

  regenImage(part: PartResponse, image: PartImage): void {
    this.run(`i${image.id}-gen`, this.projectService.regenerateImage(image.id),
      data => this.replaceImage(part, data), `Bölüm ${part.orderIndex} görsel ${image.orderIndex} yeniden üretildi.`,
      'Görsel üretilemedi. Python agent ayakta mı?');
  }

  private replacePart(data: PartResponse): void {
    this.parts.update(list => list.map(p => p.id === data.id ? data : p));
  }

  private replaceImage(part: PartResponse, data: PartImage): void {
    this.parts.update(list => list.map(p => p.id !== part.id ? p
      : { ...p, images: p.images.map(i => i.id === data.id ? data : i) }));
  }

  private run<T>(key: string, request: Observable<T>, apply: (data: T) => void, done: string, fallback: string): void {
    this.busy.set(key);
    this.message.set(null);
    request.subscribe({
      next: (data) => {
        apply(data);
        this.busy.set(null);
        this.message.set(done);
        this.changed.emit();
      },
      error: (err) => {
        // GlobalExceptionHandler 400/409'da {message: ...} döndürür
        this.message.set(err?.error?.message ?? fallback);
        this.busy.set(null);
      }
    });
  }
}
