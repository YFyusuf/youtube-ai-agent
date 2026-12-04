import { Component, inject, OnInit, signal } from '@angular/core';
import { RouterLink, ActivatedRoute } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { ProjectService, StepDetailResponse } from '../services/project';
import { PartList, PartView } from '../project-detail/cards/part-list/part-list';

@Component({
  selector: 'app-step-detail',
  imports: [RouterLink, FormsModule, PartList],
  templateUrl: './step-detail.html',
  styleUrl: './step-detail.scss'
})
export class StepDetail implements OnInit {
  private projectService = inject(ProjectService);
  private route = inject(ActivatedRoute);

  step = signal<StepDetailResponse | null>(null);
  loading = signal(true);
  error = signal<string | null>(null);

  scriptText = '';
  saving = signal(false);
  saved = signal(false);

  private stepId!: number;

  // Bu adımın ürettikleri (sesler / sahne komutları / görseller) adım sayfasında da görünür
  mediaView(type: string): PartView | null {
    return type === 'VOICE' ? 'voice' : type === 'VISUAL_PROMPTS' ? 'prompts' : type === 'IMAGES' ? 'images' : null;
  }

  ngOnInit(): void {
    const idParam = this.route.snapshot.paramMap.get('stepId');
    this.stepId = Number(idParam);
    this.loadStep();
  }

  loadStep(): void {
    this.projectService.getStep(this.stepId).subscribe({
      next: (data) => {
        this.step.set(data);
        this.scriptText = data.rawScript ?? '';
        this.loading.set(false);
      },
      error: (err) => {
        this.error.set('Adım yüklenemedi.');
        this.loading.set(false);
        console.error(err);
      }
    });
  }

  saveScript(): void {
    const text = this.scriptText.trim();
    if (!text) {
      this.error.set('Senaryo boş olamaz.');
      return;
    }

    this.saving.set(true);
    this.error.set(null);
    this.saved.set(false);

    this.projectService.saveScript(this.stepId, text).subscribe({
      next: (data) => {
        this.step.set(data);
        this.scriptText = data.rawScript ?? '';
        this.saving.set(false);
        this.saved.set(true);
      },
      error: (err) => {
        this.error.set('Senaryo kaydedilemedi.');
        this.saving.set(false);
        console.error(err);
      }
    });
  }
  generating = signal(false);
  running = signal(false);

  // Adımın ne yaptığını sayfada özetleyen açıklamalar
  private static readonly HINTS: Record<string, string> = {
    SCRIPT:
      'Senaryoyu üretir, kurallarla doğrular (kapanış sorusu, 250 karakter limiti, tekrar kalıpları) ve editör gözüyle inceler. Kullanılan model ve inceleme notları Log alanında görünür.',
    SPLIT:
      "Senaryoyu ~2 dakikalık bölümlere (~280 kelime) böler; her bölüm = 1 ses + 5 görsel. Senaryoda tek başına bir satırda --- varsa bölümler oradan alınır. Short tek bölümdür.",
    VISUAL_PROMPTS:
      "Her bölüm için, sesi boyunca sırayla gösterilecek 5 görselin İngilizce komutunu üretir. Elle yazılan komutlar ezilmez; VHS/analog stil eki üretimde otomatik eklenir.",
    VOICE:
      "Her bölüm için XTTS v2 ile kanalın referans sesiyle seslendirme üretir (audio/part-01.wav). Üretilmiş sesler atlanır.",
    IMAGES:
      "Her bölümün 5 görselini fal.ai Flux Schnell ile üretir (images/part-01-01.jpg ... part-01-05.jpg). Üretilmiş görseller atlanır.",
  };

  stepHint(): string {
    const type = this.step()?.type ?? '';
    return StepDetail.HINTS[type] ?? 'Bu adım henüz uygulanmadı; çalıştırılırsa FAILED döner.';
  }

  runThisStep(): void {
    this.running.set(true);
    this.error.set(null);

    this.projectService.runStep(this.stepId).subscribe({
      next: () => {
        // runStep özet döner; log dahil güncel hali ayrıca çekilir
        this.projectService.getStep(this.stepId).subscribe({
          next: (data) => {
            this.step.set(data);
            this.running.set(false);
            if (data.status === 'FAILED') {
              this.error.set('Adım FAILED ile bitti. Ayrıntılar Log alanında.');
            }
          },
          error: () => {
            this.running.set(false);
          }
        });
      },
      error: (err) => {
        this.error.set('Adım çalıştırılamadı. Backend/Python ayakta mı?');
        this.running.set(false);
        console.error(err);
      }
    });
  }

  generateWithAI(): void {
    this.generating.set(true);
    this.error.set(null);
    this.saved.set(false);

    this.projectService.runStep(this.stepId).subscribe({
      next: () => {
        // runStep senaryoyu üretip kaydetti; güncel halini çekelim
        this.projectService.getStep(this.stepId).subscribe({
          next: (data) => {
            this.step.set(data);
            this.scriptText = data.rawScript ?? '';
            this.generating.set(false);
            // Doğrulama döngüsünden geçemeyen senaryo FAILED döner
            if (data.status === 'FAILED') {
              this.error.set('Senaryo üretildi ama doğrulamadan geçemedi. Ayrıntılar Log alanında.');
            }
          },
          error: () => {
            this.generating.set(false);
          }
        });
      },
      error: (err) => {
        this.error.set('Otomatik üretim başarısız. Gemini/Python çalışıyor mu?');
        this.generating.set(false);
        console.error(err);
      }
    });
  }
}