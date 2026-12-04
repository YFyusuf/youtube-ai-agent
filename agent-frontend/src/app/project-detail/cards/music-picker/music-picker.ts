import { Component, computed, effect, inject, input, output, signal } from '@angular/core';
import { MusicTrack, ProjectDetailResponse, ProjectService } from '../../../services/project';

/**
 * Müzik kartı: kütüphaneden öneriler (en az kullanılan önce). Kullanıcı dinler, birini seçer
 * ya da müziksiz der. Seçim yapılmadan kurgu çalışmaz (tam otomatikte bile).
 * Kurgu bekliyorsa seçimden sonra `continued` yayılır, sayfa motoru kaldığı yerden başlatır.
 */
@Component({
  selector: 'app-music-picker',
  templateUrl: './music-picker.html',
  styleUrl: './music-picker.scss'
})
export class MusicPicker {
  private projectService = inject(ProjectService);

  project = input.required<ProjectDetailResponse>();
  // Yenileme her 2 sn'de yeni proje nesnesi getirir; liste sadece id değişince yüklenir (titreme olmasın)
  private projectId = computed(() => this.project().id);
  waiting = input(false);   // RENDER müzik seçimini bekliyor
  locked = input(false);
  changed = output<ProjectDetailResponse>();
  continued = output<void>();

  tracks = signal<MusicTrack[]>([]);
  loading = signal(false);
  busy = signal(false);
  message = signal<string | null>(null);

  constructor() {
    // Proje değişince (başka projeye geçiş) öneriler yeniden yüklenir
    effect(() => this.load(this.projectId()));
  }

  load(projectId: number): void {
    this.loading.set(true);
    this.projectService.getMusic(projectId).subscribe({
      next: (data) => { this.tracks.set(data.tracks); this.loading.set(false); },
      error: (err) => { this.loading.set(false); this.message.set(err?.error?.message ?? 'Müzikler okunamadı.'); }
    });
  }

  url(name: string): string { return this.projectService.musicUrl(name); }

  // "minimax-v2.5.mp3" -> "minimax-v2.5"
  label(name: string): string { return name.replace(/\.[a-z0-9]+$/i, ''); }

  choose(choice: string): void {
    if (this.project().musicChoice === choice) return;
    const resume = this.waiting();
    this.busy.set(true);
    this.message.set(null);
    this.projectService.selectMusic(this.project().id, choice).subscribe({
      next: (data) => {
        this.busy.set(false);
        this.changed.emit(data);
        if (resume) this.continued.emit();
      },
      error: (err) => { this.busy.set(false); this.message.set(err?.error?.message ?? 'Seçilemedi.'); }
    });
  }
}
