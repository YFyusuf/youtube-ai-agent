import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ChannelProfile, ChannelResponse, ContentType, ProjectService, Voice, VoiceEngine, WorkspaceSummary } from '../services/project';
import { CONTENT_TYPE_LABELS } from '../shared/labels';

/** Kanal satırının düzenlenen hali (kaydedilene kadar). */
interface ChannelDraft {
  channel: ChannelResponse;
  name: string;
  voiceFile: string;
  voiceEngine: VoiceEngine;
  contentType: ContentType;
  profile: ChannelProfile;
  saving: boolean;
  message: string | null;
  error: boolean;
}

type ProfileText = Exclude<keyof ChannelProfile, 'questionEnding' | 'editStyle'>;

// Profil alanları: üretim talimatlarının kanala özel kısımları (boşsa Curiosity varsayılanı)
const PROFILE_FIELDS: { key: ProfileText; label: string; hint: string; rows: number }[] = [
  { key: 'description', label: 'Kanal tanımı', hint: 'Konu, kitle, sunum. İngilizce yaz; tüm talimatlara girer.', rows: 2 },
  { key: 'tone', label: 'Ton ve anlatım kuralları', hint: 'Senaryo yazarı bunlara uyar, editör bunlarla değerlendirir.', rows: 8 },
  { key: 'review', label: 'Editör ölçütleri', hint: 'Editör senaryoyu bu kimliğe göre onaylar ya da reddeder.', rows: 4 },
  { key: 'visualRules', label: 'Görsel kuralları', hint: 'Görsel komutları yazılırken uyulacak kurallar.', rows: 2 },
  { key: 'visualStyle', label: 'Görsel stil eki', hint: 'Her görsel komutunun sonuna eklenir (İngilizce).', rows: 3 },
  { key: 'thumbnailStyle', label: 'Kapak stili', hint: 'Kapak tarzının tarifi (İngilizce).', rows: 2 },
];

/** Ayarlar: kanallar, referans sesler, çalışma alanı özeti. */
@Component({
  selector: 'app-settings',
  imports: [FormsModule],
  templateUrl: './settings.html',
  styleUrl: './settings.scss',
})
export class Settings implements OnInit {
  private projectService = inject(ProjectService);

  drafts = signal<ChannelDraft[]>([]);
  voices = signal<Voice[]>([]);
  workspace = signal<WorkspaceSummary | null>(null);
  loadError = signal<string | null>(null);

  // Yeni kanal
  newName = signal('');
  newVoice = signal('');
  creating = signal(false);
  createMessage = signal<{ text: string; error: boolean } | null>(null);

  // Yeni ses
  uploadFile = signal<File | null>(null);
  uploadName = signal('');
  uploading = signal(false);
  uploadMessage = signal<{ text: string; error: boolean } | null>(null);

  readonly profileFields = PROFILE_FIELDS;
  readonly voiceEngines: { value: VoiceEngine; label: string }[] = [
    { value: 'QWEN', label: 'Qwen3-TTS (varsayılan)' },
    { value: 'XTTS', label: 'XTTS v2 (ticari kullanıma kapalı lisans)' },
  ];
  readonly contentTypes = (Object.keys(CONTENT_TYPE_LABELS) as ContentType[])
    .map(value => ({ value, label: CONTENT_TYPE_LABELS[value] }));
  newContentType = signal<ContentType>('DOCUMENTARY');
  // Varsayılan profil metinleri (agent'tan); agent kapalıysa null
  defaults = signal<Record<string, string | boolean> | null>(null);

  // Hangi ses hangi kanallarda kullanılıyor
  voiceUsage = computed(() => {
    const usage: Record<string, string[]> = {};
    for (const d of this.drafts()) (usage[d.channel.voiceFile] ??= []).push(d.channel.name);
    return usage;
  });

  ngOnInit(): void {
    this.loadChannels();
    this.loadVoices();
    this.loadWorkspace();
    this.projectService.getProfileDefaults().subscribe({ next: d => this.defaults.set(d), error: () => {} });
  }

  private loadChannels(): void {
    this.projectService.getChannels().subscribe({
      next: list => this.drafts.set(list.map(c => this.draftOf(c))),
      error: () => this.loadError.set('Ayarlar yüklenemedi. Backend çalışıyor mu?'),
    });
  }

  private loadVoices(): void {
    this.projectService.getVoices().subscribe({
      next: list => {
        this.voices.set(list);
        if (!this.newVoice() && list.length) this.newVoice.set(list[0].file);
      },
      error: () => this.loadError.set('Ayarlar yüklenemedi. Backend çalışıyor mu?'),
    });
  }

  private loadWorkspace(): void {
    this.projectService.getWorkspace().subscribe({ next: w => this.workspace.set(w) });
  }

  private draftOf(channel: ChannelResponse): ChannelDraft {
    return { channel, name: channel.name, voiceFile: channel.voiceFile, voiceEngine: channel.voiceEngine,
      contentType: channel.contentType, profile: { ...channel.profile }, saving: false, message: null, error: false };
  }

  private patch(id: number, change: Partial<ChannelDraft>): void {
    this.drafts.update(list => list.map(d => d.channel.id === id ? { ...d, ...change } : d));
  }

  isDirty(d: ChannelDraft): boolean {
    return d.name.trim() !== d.channel.name || d.voiceFile !== d.channel.voiceFile
      || d.voiceEngine !== d.channel.voiceEngine || d.contentType !== d.channel.contentType;
  }

  setContentType(d: ChannelDraft, contentType: ContentType): void {
    this.patch(d.channel.id, { contentType, message: null });
  }

  setName(d: ChannelDraft, name: string): void { this.patch(d.channel.id, { name, message: null }); }
  setVoice(d: ChannelDraft, voiceFile: string): void { this.patch(d.channel.id, { voiceFile, message: null }); }
  setEngine(d: ChannelDraft, voiceEngine: VoiceEngine): void { this.patch(d.channel.id, { voiceEngine, message: null }); }

  // ---- Kanal profili ----
  defaultText(key: ProfileText): string {
    const value = this.defaults()?.[key];
    return typeof value === 'string' ? value : 'Curiosity varsayılanı';
  }

  setProfile(d: ChannelDraft, key: keyof ChannelProfile, value: string | boolean): void {
    this.patch(d.channel.id, { profile: { ...d.profile, [key]: value }, message: null });
  }

  // Özelleştirilmiş alan var mı (boş alanlar varsayılanı kullanır)
  isCustom(profile: ChannelProfile): boolean {
    return PROFILE_FIELDS.some(f => !!profile[f.key]?.trim()) || profile.questionEnding === false
      || profile.editStyle === 'FAST';
  }

  profileDirty(d: ChannelDraft): boolean {
    const norm = (p: ChannelProfile) => JSON.stringify(PROFILE_FIELDS.map(f => p[f.key]?.trim() || null)
      .concat([p.questionEnding === false ? 'false' : 'true', p.editStyle ?? 'DOCUMENTARY']));
    return norm(d.profile) !== norm(d.channel.profile);
  }

  // Boş alanlara varsayılan metni koy: düzenlemeye oradan başla
  copyDefaults(d: ChannelDraft): void {
    const defaults = this.defaults();
    if (!defaults) return;
    const profile = { ...d.profile };
    for (const f of PROFILE_FIELDS) {
      if (!profile[f.key]?.trim() && typeof defaults[f.key] === 'string') profile[f.key] = defaults[f.key] as string;
    }
    this.patch(d.channel.id, { profile, message: null });
  }

  saveProfile(d: ChannelDraft): void {
    this.patch(d.channel.id, { saving: true, message: null });
    this.projectService.updateChannel(d.channel.id, null, null, d.profile).subscribe({
      next: c => this.drafts.update(list => list.map(x => x.channel.id === c.id
        ? { ...this.draftOf(c), message: 'Profil kaydedildi. Bundan sonraki üretimler bu profille yazılır.' } : x)),
      error: err => this.patch(d.channel.id, { saving: false, message: this.errorText(err), error: true }),
    });
  }

  save(d: ChannelDraft): void {
    const name = d.name.trim() !== d.channel.name ? d.name.trim() : null;
    const voice = d.voiceFile !== d.channel.voiceFile ? d.voiceFile : null;
    const engine = d.voiceEngine !== d.channel.voiceEngine ? d.voiceEngine : null;
    const type = d.contentType !== d.channel.contentType ? d.contentType : null;
    this.patch(d.channel.id, { saving: true, message: null });
    this.projectService.updateChannel(d.channel.id, name, voice, null, engine, type).subscribe({
      next: c => {
        this.drafts.update(list => list.map(x => x.channel.id === c.id
          ? { ...this.draftOf(c), message: 'Kaydedildi. Yeni seslendirmeler bu sesi ve motoru kullanır.' } : x));
      },
      error: err => this.patch(d.channel.id, { saving: false, message: this.errorText(err), error: true }),
    });
  }

  createChannel(): void {
    if (!this.newName().trim() || !this.newVoice()) return;
    this.creating.set(true);
    this.createMessage.set(null);
    this.projectService.createChannel(this.newName().trim(), this.newVoice(), this.newContentType()).subscribe({
      next: c => {
        this.creating.set(false);
        this.newName.set('');
        this.createMessage.set({ text: `Kanal eklendi · klasör: ${c.slug}`, error: false });
        this.loadChannels();
        this.loadWorkspace();
      },
      error: err => {
        this.creating.set(false);
        this.createMessage.set({ text: this.errorText(err), error: true });
      },
    });
  }

  pickFile(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.uploadFile.set(input.files?.[0] ?? null);
    this.uploadMessage.set(null);
  }

  upload(input: HTMLInputElement): void {
    const file = this.uploadFile();
    if (!file) return;
    this.uploading.set(true);
    this.uploadMessage.set(null);
    this.projectService.uploadVoice(file, this.uploadName()).subscribe({
      next: v => {
        this.uploading.set(false);
        this.uploadFile.set(null);
        this.uploadName.set('');
        input.value = '';
        this.uploadMessage.set({ text: `Yüklendi: ${v.file} (${v.durationSeconds.toFixed(1)} sn). Kanala atamak için yukarıdan seç.`, error: false });
        this.loadVoices();
        this.loadWorkspace();
      },
      error: err => {
        this.uploading.set(false);
        this.uploadMessage.set({ text: this.errorText(err), error: true });
      },
    });
  }

  // Kanalın sesi klasörde yoksa listede "(dosya yok)" diye gösterilir
  hasVoice(file: string): boolean {
    return this.voices().some(v => v.file === file);
  }

  voiceUrl(file: string): string {
    return this.projectService.voiceUrl(file);
  }

  outroOf(slug: string) {
    return this.workspace()?.outros.find(o => o.channelSlug === slug) ?? null;
  }

  size(bytes: number): string {
    return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`;
  }

  private errorText(err: HttpErrorResponse): string {
    if (err.status === 413) return 'Dosya çok büyük (en fazla 50 MB).';
    return err.error?.message ?? 'İşlem tamamlanamadı. Backend çalışıyor mu?';
  }
}
