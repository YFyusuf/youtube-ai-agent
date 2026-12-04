import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';

export interface ProjectResponse {
  id: number;
  topic: string;
  title: string | null;           // metadata başlığı
  channelName: string | null;
  format: VideoFormat | null;
  overallStatus: string;
  runState: RunState;
  currentStep: string | null;     // ilk bitmemiş adım
  currentStatus: string | null;
  youtubeUrl: string | null;
  archived: boolean;
  stocked: boolean;                // paket stokta, video henüz yüklenmedi
  sourceProjectId: number | null;  // uzun videodan türetilmiş Short ise kaynak
  createdAt: string;
  stepCount: number;
}

// Sisteme gelmeden önce arşive taşınmış videolar (DB'de projesi yok)
export interface LegacyVideo {
  id: string;          // arşiv köküne göre klasör yolu
  title: string;
  channel: string;
  format: string;      // long | shorts
  date: string;
  hasVideo: boolean;
  hasThumbnail: boolean;
}

export interface StepResponse {
  id: number;
  type: string;
  status: string;
  orderIndex: number;
  log: string | null;          // sonuç ya da hata sebebi
  startedAt: string | null;
  finishedAt: string | null;
}

export type PipelineMode = 'HYBRID' | 'AUTO';
// Motor durumu: IDLE / ACTIVE / onay bekliyor / ücretli API onayı bekliyor
export type RunState = 'IDLE' | 'ACTIVE' | 'AWAITING_APPROVAL' | 'AWAITING_PAID_APPROVAL';

export type VideoFormat = 'LONG' | 'SHORT';

// Seslendirme motoru: Qwen3-TTS (varsayılan) ya da XTTS v2
export type VoiceEngine = 'QWEN' | 'XTTS';
// Kanalın içerik türü: anlatıcılı belgesel ya da karakterli dizi
export type ContentType = 'DOCUMENTARY' | 'SERIES';

export interface ChannelResponse {
  id: number;
  slug: string;
  name: string;
  voiceFile: string;
  voiceEngine: VoiceEngine;
  contentType: ContentType;
  profile: ChannelProfile;
}

// Kanal profili: üretim talimatlarının kanala özel kısımları.
// Boş (null/"") alan agent'taki varsayılanı (Curiosity of Things) kullanır.
export interface ChannelProfile {
  description: string | null;
  tone: string | null;
  review: string | null;
  visualRules: string | null;
  visualStyle: string | null;
  thumbnailStyle: string | null;
  questionEnding: boolean | null;   // null: açık
  editStyle: 'DOCUMENTARY' | 'FAST' | null;  // Short kurgusu; null: belgesel
}

// Uzun videodan Short olacak an: çalışma başlığı, açılış cümlesi, odak (Türkçe)
export interface ShortIdea {
  title: string;
  hook: string;
  angle: string;
}

export interface ShortIdeasResponse {
  ideas: ShortIdea[];
  llm: string;   // kullanılan model (ücretli API kullanıldıysa maliyeti)
}

// Referans ses (assets/voices)
export interface Voice {
  file: string;
  durationSeconds: number;
  bytes: number;
}

// Ayarlar: çalışma alanı özeti
export interface WorkspaceSummary {
  baseDir: string;
  archiveDir: string;
  archiveAvailable: boolean;   // Drive bağlı mı
  voices: number;
  musicTracks: number;
  thumbnailFont: string | null;  // null: Windows Impact kullanılır
  outros: { channelSlug: string; image: boolean; voices: number }[];
}

export interface MetadataResponse {
  title: string;
  titleOptions: string[];
  description: string;
  tags: string[];
}

export interface ProjectDetailResponse {
  id: number;
  topic: string;
  folderName: string | null;
  channel: ChannelResponse | null;
  format: VideoFormat | null;
  directory: string;   // diskteki kök klasör
  mode: PipelineMode;
  runState: RunState;
  stopRequested: boolean;
  metadata: MetadataResponse | null;
  thumbnailCount: number;          // kapak adayı sayısı
  thumbnailSelected: number | null; // seçili aday (1'den başlar)
  youtubeUrl: string | null;
  instagramUrl: string | null;
  publishedAt: string | null;
  archiveDir: string | null;   // doluysa proje Drive'a taşındı
  stockDir: string | null;     // doluysa paket stokta, video henüz yüklenmedi
  sourceProjectId: number | null;  // uzun videodan türetilmiş Short ise kaynak proje
  shortAngle: string | null;       // türetilmiş Short'un odaklandığı an
  musicChoice: string | null;      // fon müziği: null = seçilmedi (kurgu bekler), 'NONE' = müziksiz, aksi hâlde dosya adı
  seriesId: number | null;         // dizi bölümüyse dizi ve bölüm numarası
  episodeNumber: number | null;
  overallStatus: string;
  createdAt: string;
  steps: StepResponse[];
}
// Dizi karakteri: tag senaryodaki replik etiketi ([MIRA_VALE]: ...), sonradan değişmez
export interface SeriesCharacter {
  id: number;
  name: string;
  tag: string;
  appearance: string | null;        // görünüş (görsel için, İngilizce)
  personality: string | null;       // kişilik ve konuşma tarzı (senaryo için)
  voiceDescription: string | null;  // ses tarifi
  hasImage: boolean;                // onaylı karakter görseli var mı
  hasVoice: boolean;                // onaylı karakter sesi var mı
}
export type CharacterInput = Pick<SeriesCharacter, 'name' | 'appearance' | 'personality' | 'voiceDescription'>;

export interface SeriesResponse {
  id: number;
  channelId: number;
  channelName: string;
  name: string;
  premise: string | null;   // dünya/hikâye özeti (İngilizce, senaryo yazarına gider)
  dialogueShare: number | null;   // konuşma payı sınırı, yüzde (null = %35)
  episodeCount: number;
  characters: SeriesCharacter[];
}

// Fon müziği kütüphanesinden öneriler (tek seferlik üretilmiş parçalar)
export interface MusicTrack {
  name: string;          // dosya adı (assets/library/music)
  uses: number;          // başka kaç videoda seçildi
  recommended: boolean;  // en az kullanılan: önerilen
}
export interface MusicOptions {
  choice: string | null;
  tracks: MusicTrack[];
}

// Bölüm: bir ses dosyası (~2 dk) + sesi boyunca sırayla gösterilen görseller
export interface PartResponse {
  id: number;
  orderIndex: number;
  text: string;
  audioFile: string | null;
  images: PartImage[];
}

export interface PartImage {
  id: number;
  orderIndex: number;        // bölümdeki sıra (1-5)
  prompt: string | null;
  manualPrompt: boolean;     // elle yazıldıysa görsel komutları adımı ezmez
  file: string | null;
  // Hızlı kesim vuruşu (belgesel düzende beatText null, source 'AI')
  beatText: string | null;
  source: 'AI' | 'STOCK' | 'UPLOAD';
  query: string | null;      // gerçek fotoğraf arama sorgusu (Pexels)
  credit: string | null;     // "Fotoğrafçı / Pexels" ya da "Kendi görselin"
  hasVideo: boolean;         // Veo klibi var: kurguda görselin yerine oynar
  videoModel: string | null; // LITE | FAST
  motion: 'SPEECH' | 'AMBIENT' | null;  // dizi sahnesi: konuşma / ortam klibi, null = durağan
}

// Veo modeli ve tahmini fiyatı (sessiz 720p)
export interface VeoModel {
  key: string;
  label: string;
  perSecond: number;  // $ / sn
  clip4s: number;     // 4 sn'lik klibin tahmini maliyeti ($)
}
// Karakterli sahne: kartlarla çekilir, model/süre sabit
export interface CharacterClip {
  model: string;
  seconds: number;
  cost: number;
}
export interface VeoModels {
  defaultModel: string;
  models: VeoModel[];
  characterClip: CharacterClip | null;
}

export interface StepDetailResponse {
  id: number;
  type: string;
  status: string;
  orderIndex: number;
  log: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  projectId: number;
  projectTopic: string;
  rawScript: string | null;
  seriesId: number | null;
}

@Injectable({
  providedIn: 'root'
})
export class ProjectService {
  private http = inject(HttpClient);
  private baseUrl = 'http://localhost:8080/api/projects';

  getAllProjects(): Observable<ProjectResponse[]> {
    return this.http.get<ProjectResponse[]>(this.baseUrl);
  }

  getProject(id: number): Observable<ProjectDetailResponse> {
    return this.http.get<ProjectDetailResponse>(`${this.baseUrl}/${id}`);
  }
  // ---- Uzun videodan Short türetme ----
  getDerivedShorts(projectId: number): Observable<ProjectResponse[]> {
    return this.http.get<ProjectResponse[]>(`${this.baseUrl}/${projectId}/shorts`);
  }
  getShortIdeas(projectId: number): Observable<ShortIdea[]> {
    return this.http.get<ShortIdea[]>(`${this.baseUrl}/${projectId}/shorts/ideas`);
  }
  // Önce abonelikler; ücretli API gerekirse 402 döner, kullanıcı onaylarsa allowPaidApi=true
  generateShortIdeas(projectId: number, allowPaidApi = false): Observable<ShortIdeasResponse> {
    return this.http.post<ShortIdeasResponse>(
      `${this.baseUrl}/${projectId}/shorts/ideas?allowPaidApi=${allowPaidApi}`, {});
  }
  // channelId null: Short kaynağın kanalında açılır
  createShort(projectId: number, idea: ShortIdea, channelId: number | null = null): Observable<ProjectResponse> {
    const query = channelId === null ? '' : `?channelId=${channelId}`;
    return this.http.post<ProjectResponse>(`${this.baseUrl}/${projectId}/shorts${query}`, idea);
  }

  getChannels(): Observable<ChannelResponse[]> {
    return this.http.get<ChannelResponse[]>('http://localhost:8080/api/channels');
  }

  // ---- Ayarlar ----
  createChannel(name: string, voiceFile: string, contentType: ContentType = 'DOCUMENTARY'): Observable<ChannelResponse> {
    return this.http.post<ChannelResponse>('http://localhost:8080/api/channels', { name, voiceFile, contentType });
  }
  // null alan (ve profil) değişmez; slug hiç değişmez
  updateChannel(id: number, name: string | null, voiceFile: string | null,
                profile: ChannelProfile | null = null,
                voiceEngine: VoiceEngine | null = null,
                contentType: ContentType | null = null): Observable<ChannelResponse> {
    return this.http.put<ChannelResponse>(`http://localhost:8080/api/channels/${id}`,
      { name, voiceFile, voiceEngine, contentType, profile });
  }
  // Profil alanlarının varsayılan metinleri (agent'tan; agent kapalıysa hata)
  getProfileDefaults(): Observable<Record<string, string | boolean>> {
    return this.http.get<Record<string, string | boolean>>('http://localhost:8080/api/settings/profile-defaults');
  }
  getVoices(): Observable<Voice[]> {
    return this.http.get<Voice[]>('http://localhost:8080/api/voices');
  }
  voiceUrl(file: string): string {
    return `http://localhost:8080/api/voices/${encodeURIComponent(file)}`;
  }
  uploadVoice(file: File, name: string): Observable<Voice> {
    const form = new FormData();
    form.append('file', file);
    if (name.trim()) form.append('name', name.trim());
    return this.http.post<Voice>('http://localhost:8080/api/voices', form);
  }
  getWorkspace(): Observable<WorkspaceSummary> {
    return this.http.get<WorkspaceSummary>('http://localhost:8080/api/settings/workspace');
  }
  // channelId/format boş giderse backend varsayılan kanal + LONG kullanır;
  // seriesId doluysa proje o dizinin bir sonraki bölümü olur
  createProject(topic: string, folderName?: string, channelId?: number | null,
                format?: VideoFormat, seriesId: number | null = null): Observable<ProjectResponse> {
    return this.http.post<ProjectResponse>(this.baseUrl, {
      topic,
      folderName: folderName || null,
      channelId: channelId ?? null,
      format: format ?? null,
      seriesId
    });
  }

  // ---- Diziler ----
  getSeries(channelId: number | null = null): Observable<SeriesResponse[]> {
    const query = channelId === null ? '' : `?channelId=${channelId}`;
    return this.http.get<SeriesResponse[]>(`http://localhost:8080/api/series${query}`);
  }
  createSeries(channelId: number, name: string, premise: string | null): Observable<SeriesResponse> {
    return this.http.post<SeriesResponse>('http://localhost:8080/api/series', { channelId, name, premise });
  }
  updateSeries(id: number, name: string, premise: string | null,
               dialogueShare: number | null): Observable<SeriesResponse> {
    return this.http.put<SeriesResponse>(`http://localhost:8080/api/series/${id}`, { name, premise, dialogueShare });
  }
  // Videoyu sil: kayıt + SSD klasörü (Drive arşivi ve stok kalır)
  deleteProject(id: number): Observable<{ deletedFolder?: string }> {
    return this.http.delete<{ deletedFolder?: string }>(`${this.baseUrl}/${id}`);
  }
  deleteSeries(id: number): Observable<void> {
    return this.http.delete<void>(`http://localhost:8080/api/series/${id}`);
  }
  addCharacter(seriesId: number, input: CharacterInput): Observable<SeriesCharacter> {
    return this.http.post<SeriesCharacter>(`http://localhost:8080/api/series/${seriesId}/characters`, input);
  }
  updateCharacter(id: number, input: CharacterInput): Observable<SeriesCharacter> {
    return this.http.put<SeriesCharacter>(`http://localhost:8080/api/series/characters/${id}`, input);
  }
  deleteCharacter(id: number): Observable<void> {
    return this.http.delete<void>(`http://localhost:8080/api/series/characters/${id}`);
  }
  // Karakter kartı görseli: adaylar (en yenisi önce), yeni aday üret (fal.ai), onayla
  getImageCandidates(characterId: number): Observable<string[]> {
    return this.http.get<string[]>(`http://localhost:8080/api/series/characters/${characterId}/image-candidates`);
  }
  generateCharacterImage(characterId: number): Observable<string[]> {
    return this.http.post<string[]>(`http://localhost:8080/api/series/characters/${characterId}/image-candidates`, {});
  }
  approveCharacterImage(characterId: number, file: string): Observable<SeriesCharacter> {
    return this.http.put<SeriesCharacter>(`http://localhost:8080/api/series/characters/${characterId}/image`, { file });
  }
  characterImageUrl(characterId: number, version = 0): string {
    return `http://localhost:8080/api/series/characters/${characterId}/image?v=${version}`;
  }
  characterCandidateUrl(characterId: number, file: string): string {
    return `http://localhost:8080/api/series/characters/${characterId}/image-candidates/${encodeURIComponent(file)}`;
  }
  // Karakter kartı sesi: ses tarifinden aday üret (yerelde), dinle, onayla
  getVoiceCandidates(characterId: number): Observable<string[]> {
    return this.http.get<string[]>(`http://localhost:8080/api/series/characters/${characterId}/voice-candidates`);
  }
  generateCharacterVoice(characterId: number): Observable<string[]> {
    return this.http.post<string[]>(`http://localhost:8080/api/series/characters/${characterId}/voice-candidates`, {});
  }
  approveCharacterVoice(characterId: number, file: string): Observable<SeriesCharacter> {
    return this.http.put<SeriesCharacter>(`http://localhost:8080/api/series/characters/${characterId}/voice`, { file });
  }
  characterVoiceUrl(characterId: number, version = 0): string {
    return `http://localhost:8080/api/series/characters/${characterId}/voice?v=${version}`;
  }
  characterVoiceCandidateUrl(characterId: number, file: string): string {
    return `http://localhost:8080/api/series/characters/${characterId}/voice-candidates/${encodeURIComponent(file)}`;
  }
  updateFolder(projectId: number, folderName: string): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(
      `${this.baseUrl}/${projectId}/folder`,
      { folderName }
    );
  }
  updateMetadata(projectId: number, title: string, description: string, tags: string[]): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/metadata`, { title, description, tags });
  }

  // Kapak adayı görseli; v: yeniden üretim sonrası önbelleği kırmak için
  thumbnailUrl(projectId: number, index: number, v?: string | null): string {
    return `${this.baseUrl}/${projectId}/thumbnails/${index}?v=${encodeURIComponent(v ?? '')}`;
  }
  selectThumbnail(projectId: number, index: number): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/thumbnail`, { index });
  }

  // Fon müziği: öneriler, dinleme, seçim ('NONE' = müziksiz). Seçilmeden kurgu beklemede kalır.
  getMusic(projectId: number): Observable<MusicOptions> {
    return this.http.get<MusicOptions>(`${this.baseUrl}/${projectId}/music`);
  }
  selectMusic(projectId: number, choice: string): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/music`, { choice });
  }
  musicUrl(name: string): string {
    return `http://localhost:8080/api/music/library/${encodeURIComponent(name)}`;
  }

  // Yayın paketi: indirilecek dosyalar ve yayın linkinin kaydı
  finalVideoDownloadUrl(projectId: number): string { return `${this.baseUrl}/${projectId}/video?download=true`; }
  finalThumbnailDownloadUrl(projectId: number): string { return `${this.baseUrl}/${projectId}/thumbnail?download=true`; }
  // Şimdi paylaşmayacağım: paket Drive'daki stok klasörüne, sonra arşive
  addToStock(projectId: number): Observable<ProjectDetailResponse> {
    return this.http.post<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/stock`, {});
  }
  markPublished(projectId: number, youtubeUrl: string, instagramUrl: string | null): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/publication`, { youtubeUrl, instagramUrl });
  }

  // ---- Galeri ----
  coverUrl(projectId: number): string { return `${this.baseUrl}/${projectId}/cover`; }
  getLegacyVideos(): Observable<LegacyVideo[]> {
    return this.http.get<LegacyVideo[]>('http://localhost:8080/api/archive/legacy');
  }
  legacyFileUrl(id: string, kind: 'video' | 'thumbnail'): string {
    return `http://localhost:8080/api/archive/legacy/file?id=${encodeURIComponent(id)}&kind=${kind}`;
  }

  // ---- Pipeline motoru ----
  private pipeline(projectId: number, action: string): Observable<ProjectDetailResponse> {
    return this.http.post<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/pipeline/${action}`, {});
  }
  startPipeline(projectId: number) { return this.pipeline(projectId, 'start'); }
  approve(projectId: number) { return this.pipeline(projectId, 'approve'); }
  approvePaid(projectId: number) { return this.pipeline(projectId, 'approve-paid'); }
  stopPipeline(projectId: number) { return this.pipeline(projectId, 'stop'); }
  setMode(projectId: number, mode: PipelineMode): Observable<ProjectDetailResponse> {
    return this.http.put<ProjectDetailResponse>(`${this.baseUrl}/${projectId}/pipeline/mode`, { mode });
  }

  // Part dosyaları (tarayıcıda dinleme/görme); v: önbelleği kırmak için
  partAudioUrl(partId: number, v?: string | null): string {
    return `${this.baseUrl}/parts/${partId}/audio?v=${encodeURIComponent(v ?? '')}`;
  }
  partImageUrl(imageId: number, v?: string | null): string {
    return `${this.baseUrl}/part-images/${imageId}/file?v=${encodeURIComponent(v ?? '')}`;
  }

  // Kurgulanmış final video; v: yeni render sonrası önbelleği kırmak için
  projectVideoUrl(projectId: number, v?: string | null): string {
    return `${this.baseUrl}/${projectId}/video?v=${encodeURIComponent(v ?? '')}`;
  }

  runStep(stepId: number): Observable<StepResponse> {
    return this.http.post<StepResponse>(`${this.baseUrl}/steps/${stepId}/run`, {});
  }
  getStep(stepId: number): Observable<StepDetailResponse> {
    return this.http.get<StepDetailResponse>(`${this.baseUrl}/steps/${stepId}`);
  }
  saveScript(stepId: number, script: string): Observable<StepDetailResponse> {
    return this.http.post<StepDetailResponse>(
      `${this.baseUrl}/steps/${stepId}/script`,
      { script }
    );
  }
  getParts(projectId: number): Observable<PartResponse[]> {
    return this.http.get<PartResponse[]>(`${this.baseUrl}/${projectId}/parts`);
  }
  updatePart(partId: number, text: string): Observable<PartResponse> {
    return this.http.put<PartResponse>(`${this.baseUrl}/parts/${partId}`, { text });
  }
  regeneratePartAudio(partId: number): Observable<PartResponse> {
    return this.http.post<PartResponse>(`${this.baseUrl}/parts/${partId}/tts`, {});
  }
  // Bölümdeki tek görsel: komutu değiştir (boş: görsel komutları adımı yazar) / yeniden üret
  updateImagePrompt(imageId: number, prompt: string | null): Observable<PartImage> {
    return this.http.put<PartImage>(`${this.baseUrl}/part-images/${imageId}`, { prompt });
  }
  // Hızlı kesim vuruşu: tür (AI | STOCK) + komut ya da arama sorgusu
  updateBeatImage(imageId: number, source: 'AI' | 'STOCK', prompt: string | null, query: string | null): Observable<PartImage> {
    return this.http.put<PartImage>(`${this.baseUrl}/part-images/${imageId}`, { source, prompt, query });
  }
  uploadImage(imageId: number, file: File): Observable<PartImage> {
    const form = new FormData();
    form.append('file', file);
    return this.http.post<PartImage>(`${this.baseUrl}/part-images/${imageId}/upload`, form);
  }
  regenerateImage(imageId: number): Observable<PartImage> {
    return this.http.post<PartImage>(`${this.baseUrl}/part-images/${imageId}/generate`, {});
  }
  // Sahne klibi (Veo, ücretli: sadece tıklayınca)
  veoModels(): Observable<VeoModels> {
    return this.http.get<VeoModels>(`${this.baseUrl}/veo-models`);
  }
  generateSceneVideo(imageId: number, model: string): Observable<PartImage> {
    return this.http.post<PartImage>(`${this.baseUrl}/part-images/${imageId}/video?model=${encodeURIComponent(model)}`, {});
  }
  removeSceneVideo(imageId: number): Observable<PartImage> {
    return this.http.delete<PartImage>(`${this.baseUrl}/part-images/${imageId}/video`);
  }
  partVideoUrl(imageId: number, v?: string | null): string {
    return `${this.baseUrl}/part-images/${imageId}/video?v=${encodeURIComponent(v ?? '')}`;
  }
}
