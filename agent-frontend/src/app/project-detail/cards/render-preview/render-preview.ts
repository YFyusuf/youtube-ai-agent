import { Component, computed, inject, input } from '@angular/core';
import { ProjectService } from '../../../services/project';

/** Kurgu kartı: hibrit modda onaylamadan önce videoyu izle. */
@Component({
  selector: 'app-render-preview',
  template: `<video class="step-video" controls preload="metadata" [src]="url()"></video>`,
  styles: `.step-video {
    display: block; width: 100%; max-width: 720px; max-height: 70vh; margin: 12px 0 0 40px;
    border-radius: 8px; background: #000;
  }`
})
export class RenderPreview {
  private projectService = inject(ProjectService);

  projectId = input.required<number>();
  version = input<string | null>(null); // yeni render sonrası önbelleği kırmak için

  url = computed(() => this.projectService.projectVideoUrl(this.projectId(), this.version()));
}
