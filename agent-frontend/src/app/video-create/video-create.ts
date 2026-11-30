import { Component, inject, OnInit, signal } from '@angular/core';
import { Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { ChannelResponse, ProjectService, VideoFormat } from '../services/project';

@Component({
  selector: 'app-video-create',
  imports: [FormsModule],
  templateUrl: './video-create.html',
  styleUrl: './video-create.scss'
})
export class VideoCreate implements OnInit {
  private projectService = inject(ProjectService);
  private router = inject(Router);

  topicValue = '';
  folderValue = '';
  channelId: number | null = null;
  format: VideoFormat = 'LONG';
  channels = signal<ChannelResponse[]>([]);
  submitting = signal(false);
  error = signal<string | null>(null);

  ngOnInit(): void {
    // Kanal listesi gelmezse form yine çalışır; backend varsayılan kanalı kullanır
    this.projectService.getChannels().subscribe({
      next: (list) => {
        this.channels.set(list);
        if (this.channelId === null && list.length > 0) this.channelId = list[0].id;
      },
      error: (err) => console.error(err)
    });
  }

  create(): void {
    const value = this.topicValue.trim();
    if (!value) {
      this.error.set('Lütfen bir konu gir.');
      return;
    }

    this.submitting.set(true);
    this.error.set(null);

    this.projectService.createProject(value, this.folderValue.trim(), this.channelId, this.format).subscribe({
      next: (project) => {
        this.router.navigate(['/projects', project.id]);
      },
      error: (err) => {
        this.error.set('Proje oluşturulamadı. Backend çalışıyor mu?');
        this.submitting.set(false);
        console.error(err);
      }
    });
  }
}
