import { Component, effect, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { CharacterClip, PartImage, PartResponse, ProjectService, VeoModel } from '../../../services/project';

export type PartView = 'voice' | 'prompts' | 'images';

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
  series = input(false);         // dizi bölümü: sahneler Veo ile hareketlendirilebilir
  // Hangi adımın içinde: voice (metin + ses) | prompts (sahne komutları) | images (görseller + klipler)
  view = input<PartView>('images');
  // Veo modelleri (fiyatlı); seçim tarayıcıda hatırlanır, varsayılan en ucuz (Lite)
  veoModels = signal<VeoModel[]>([]);
  characterClip = signal<CharacterClip | null>(null);
  veoModel = signal('LITE');
  private veoLoaded = false;

  constructor() {
    effect(() => {
      this.version();
      this.load(this.projectId());
    });
    effect(() => {
      if (this.series() && this.view() === 'images' && !this.veoLoaded) this.loadVeoModels();
    });
  }

  private loadVeoModels(): void {
    this.veoLoaded = true;
    this.projectService.veoModels().subscribe({
      next: (data) => {
        this.veoModels.set(data.models);
        this.characterClip.set(data.characterClip ?? null);
        let saved: string | null = null;
        try { saved = localStorage.getItem('veoModel'); } catch { /* test ortamı */ }
        const keys = data.models.map(m => m.key);
        this.veoModel.set(saved && keys.includes(saved) ? saved : data.defaultModel);
      },
      error: () => { this.veoLoaded = false; }   // agent kapalı: sonraki yüklemede tekrar dener
    });
  }

  chooseVeoModel(key: string): void {
    this.veoModel.set(key);
    try { localStorage.setItem('veoModel', key); } catch { /* test ortamı */ }
  }

  // "Veo 3.1 Lite · ~$0,12 / 4 sn (en ucuz)"
  veoOptionLabel(model: VeoModel | undefined): string {
    if (!model) return '';
    const cheapest = Math.min(...this.veoModels().map(m => m.clip4s));
    const price = model.clip4s.toFixed(2).replace('.', ',');
    return `${model.label} · ~$${price} / 4 sn${model.clip4s === cheapest ? ' (en ucuz)' : ''}`;
  }

  // Komutta [ETİKET] varsa karakterli sahne: kartlarla çekilir (model seçimi uygulanmaz)
  isCharacterScene(image: PartImage): boolean {
    return /\[[A-Z0-9]+(?:_[A-Z0-9]+)*\]/.test(image.prompt ?? '');
  }

  private price(value: number): string { return value.toFixed(2).replace('.', ','); }

  characterClipHint(): string {
    const c = this.characterClip();
    return c ? `Karakterli sahneler kartlarla ${c.seconds} sn çekilir (Veo ${c.model === 'FAST' ? 'Fast' : c.model}, ~$${this.price(c.cost)}).` : '';
  }

  clipPriceLabel(image: PartImage): string {
    const c = this.characterClip();
    if (this.isCharacterScene(image) && c) return `karakter kartlarıyla, ${c.seconds} sn · ~$${this.price(c.cost)}`;
    return this.veoOptionLabel(this.chosenVeo());
  }

  motionLabel(image: PartImage): string | null {
    if (image.motion === 'SPEECH') return 'konuşma · video';
    if (image.motion === 'AMBIENT') return 'ortam · video';
    return null;
  }

  chosenVeo(): VeoModel | undefined {
    return this.veoModels().find(m => m.key === this.veoModel());
  }

  videoUrl(image: PartImage): string {
    return this.projectService.partVideoUrl(image.id, `${image.videoModel}-${image.file}`);
  }

  // Tıklama ücretli onaydır: model ve fiyat düğmenin üstünde ve seçimde yazar
  animate(part: PartResponse, image: PartImage): void {
    const name = this.chosenVeo()?.label ?? this.veoModel();
    this.run(`i${image.id}-veo`, this.projectService.generateSceneVideo(image.id, this.veoModel()),
      data => this.replaceImage(part, data), `Bölüm ${part.orderIndex} sahne ${image.orderIndex}: ${name} klibi hazır.`,
      'Klip üretilemedi. Python agent ayakta mı?');
  }

  removeVideo(part: PartResponse, image: PartImage): void {
    this.run(`i${image.id}-unveo`, this.projectService.removeSceneVideo(image.id),
      data => this.replaceImage(part, data),
      `Bölüm ${part.orderIndex} sahne ${image.orderIndex}: klip kaldırıldı, görsel kullanılacak.`, 'Klip kaldırılamadı.');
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
