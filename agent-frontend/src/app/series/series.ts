import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { ChannelResponse, CharacterInput, ProjectService, SeriesCharacter, SeriesResponse } from '../services/project';

// Sayı kutusu boşken null ya da '' verir: ikisi de "varsayılan" demek
function shareOf(value: number | string | null): number | null {
  return value === null || value === '' ? null : Number(value);
}

/** Düzenlenen dizi (kaydedilene kadar); karakterler kendi düzenleme kopyalarıyla. */
interface SeriesDraft {
  series: SeriesResponse;
  name: string;
  premise: string;
  dialogueShare: number | null;   // boş = varsayılan %35
  characters: CharacterDraft[];
  newCharacter: string;
  message: string | null;
  error: boolean;
}

interface CharacterDraft {
  character: SeriesCharacter;
  input: { name: string; appearance: string; personality: string; voiceDescription: string };
  message: string | null;
  error: boolean;
  candidates: string[];     // görsel adayları, en yenisi önce
  generating: boolean;
  imageVersion: number;     // onaylı görsel değişince tarayıcı yeniden yüklesin
  voiceCandidates: string[];
  voicing: boolean;
  voiceVersion: number;
}

/** Diziler: dizi ekle/düzenle/sil, karakter kartları (görsel ve ses kartları sonraki adımda). */
@Component({
  selector: 'app-series',
  imports: [FormsModule, RouterLink],
  templateUrl: './series.html',
  styleUrl: './series.scss',
})
export class SeriesPage implements OnInit {
  private projectService = inject(ProjectService);

  channels = signal<ChannelResponse[]>([]);
  drafts = signal<SeriesDraft[]>([]);
  loadError = signal<string | null>(null);
  busy = signal(false);

  // Sadece içerik türü Dizi olan kanallara dizi eklenir
  seriesChannels = computed(() => this.channels().filter(c => c.contentType === 'SERIES'));
  newChannelId = signal<number | null>(null);
  newName = signal('');
  createMessage = signal<{ text: string; error: boolean } | null>(null);

  ngOnInit(): void {
    this.projectService.getChannels().subscribe({
      next: list => {
        this.channels.set(list);
        this.newChannelId.set(this.seriesChannels()[0]?.id ?? null);
      },
      error: () => this.loadError.set('Kanallar yüklenemedi. Backend çalışıyor mu?'),
    });
    this.load();
  }

  private load(): void {
    this.projectService.getSeries().subscribe({
      next: list => {
        this.drafts.set(list.map(s => this.draftOf(s)));
        list.forEach(s => s.characters.forEach(c => this.loadCandidates(s.id, c.id)));
      },
      error: () => this.loadError.set('Diziler yüklenemedi. Backend çalışıyor mu?'),
    });
  }

  private draftOf(series: SeriesResponse, message: string | null = null): SeriesDraft {
    return { series, name: series.name, premise: series.premise ?? '', dialogueShare: series.dialogueShare,
      characters: series.characters.map(c => this.characterDraft(c)), newCharacter: '', message, error: false };
  }

  private characterDraft(character: SeriesCharacter, message: string | null = null,
                         keep?: CharacterDraft): CharacterDraft {
    return { character, message, error: false, input: { name: character.name,
      appearance: character.appearance ?? '', personality: character.personality ?? '',
      voiceDescription: character.voiceDescription ?? '' },
      candidates: keep?.candidates ?? [], generating: false, imageVersion: keep?.imageVersion ?? Date.now(),
      voiceCandidates: keep?.voiceCandidates ?? [], voicing: false, voiceVersion: keep?.voiceVersion ?? Date.now() };
  }

  // Sayfa açılınca her karakterin görsel ve ses adayları yüklenir
  private loadCandidates(seriesId: number, characterId: number): void {
    this.projectService.getImageCandidates(characterId).subscribe({
      next: candidates => this.patchCharacter(seriesId, characterId, { candidates }),
      error: () => {},
    });
    this.projectService.getVoiceCandidates(characterId).subscribe({
      next: voiceCandidates => this.patchCharacter(seriesId, characterId, { voiceCandidates }),
      error: () => {},
    });
  }

  generateVoice(d: SeriesDraft, c: CharacterDraft): void {
    if (this.characterDirty(c)) {
      this.patchCharacter(d.series.id, c.character.id,
        { message: 'Önce değişiklikleri kaydet; ses kayıtlı tariften üretilir.', error: true });
      return;
    }
    this.patchCharacter(d.series.id, c.character.id, { voicing: true, message: null, error: false });
    this.projectService.generateCharacterVoice(c.character.id).subscribe({
      next: voiceCandidates => this.patchCharacter(d.series.id, c.character.id, { voiceCandidates, voicing: false,
        message: 'Yeni ses adayı hazır. Dinle, beğendiğini onayla.' }),
      error: err => this.patchCharacter(d.series.id, c.character.id,
        { voicing: false, message: this.errorText(err), error: true }),
    });
  }

  approveVoice(d: SeriesDraft, c: CharacterDraft, file: string): void {
    this.projectService.approveCharacterVoice(c.character.id, file).subscribe({
      next: saved => this.patchCharacter(d.series.id, c.character.id, { character: saved, voiceVersion: Date.now(),
        message: 'Ses onaylandı. Bu karakter bölümlerde hep bu sesle konuşacak.', error: false }),
      error: err => this.patchCharacter(d.series.id, c.character.id, { message: this.errorText(err), error: true }),
    });
  }

  voiceUrl(c: CharacterDraft): string {
    return this.projectService.characterVoiceUrl(c.character.id, c.voiceVersion);
  }

  voiceCandidateUrl(c: CharacterDraft, file: string): string {
    return this.projectService.characterVoiceCandidateUrl(c.character.id, file);
  }

  private patchCharacter(seriesId: number, characterId: number, change: Partial<CharacterDraft>): void {
    this.replace(seriesId, x => ({ ...x, characters: x.characters.map(y =>
      y.character.id === characterId ? { ...y, ...change } : y) }));
  }

  generateImage(d: SeriesDraft, c: CharacterDraft): void {
    if (this.characterDirty(c)) {
      this.patchCharacter(d.series.id, c.character.id,
        { message: 'Önce değişiklikleri kaydet; görsel kayıtlı tariften üretilir.', error: true });
      return;
    }
    this.patchCharacter(d.series.id, c.character.id, { generating: true, message: null, error: false });
    this.projectService.generateCharacterImage(c.character.id).subscribe({
      next: candidates => this.patchCharacter(d.series.id, c.character.id, { candidates, generating: false,
        message: 'Yeni aday hazır. Beğendiğini onayla.' }),
      error: err => this.patchCharacter(d.series.id, c.character.id,
        { generating: false, message: this.errorText(err), error: true }),
    });
  }

  approveImage(d: SeriesDraft, c: CharacterDraft, file: string): void {
    this.projectService.approveCharacterImage(c.character.id, file).subscribe({
      next: saved => this.patchCharacter(d.series.id, c.character.id, { character: saved, imageVersion: Date.now(),
        message: 'Görsel onaylandı. Bu karakterin sahneleri bu görseli referans alacak.', error: false }),
      error: err => this.patchCharacter(d.series.id, c.character.id, { message: this.errorText(err), error: true }),
    });
  }

  imageUrl(c: CharacterDraft): string {
    return this.projectService.characterImageUrl(c.character.id, c.imageVersion);
  }

  candidateUrl(c: CharacterDraft, file: string): string {
    return this.projectService.characterCandidateUrl(c.character.id, file);
  }

  // Dizi kaydını yerinde güncelle (diğer dizilerin düzenlemeleri kaybolmasın)
  private replace(id: number, change: (d: SeriesDraft) => SeriesDraft): void {
    this.drafts.update(list => list.map(d => d.series.id === id ? change(d) : d));
  }

  createSeries(): void {
    const channelId = this.newChannelId();
    if (channelId === null || !this.newName().trim()) return;
    this.busy.set(true);
    this.createMessage.set(null);
    this.projectService.createSeries(channelId, this.newName().trim(), null).subscribe({
      next: s => {
        this.busy.set(false);
        this.newName.set('');
        this.drafts.update(list => [...list, this.draftOf(s, 'Dizi eklendi. Hikâye özetini ve karakterleri yaz.')]);
      },
      error: err => {
        this.busy.set(false);
        this.createMessage.set({ text: this.errorText(err), error: true });
      },
    });
  }

  seriesDirty(d: SeriesDraft): boolean {
    return d.name.trim() !== d.series.name || (d.premise.trim() || null) !== (d.series.premise ?? null)
      || shareOf(d.dialogueShare) !== d.series.dialogueShare;
  }

  saveSeries(d: SeriesDraft): void {
    this.projectService.updateSeries(d.series.id, d.name.trim(), d.premise.trim() || null,
      shareOf(d.dialogueShare)).subscribe({
      next: s => this.replace(s.id, x => ({ ...x, series: s, name: s.name, premise: s.premise ?? '',
        dialogueShare: s.dialogueShare,
        message: 'Kaydedildi.', error: false })),
      error: err => this.replace(d.series.id, x => ({ ...x, message: this.errorText(err), error: true })),
    });
  }

  deleteSeries(d: SeriesDraft): void {
    if (!confirm(`"${d.series.name}" dizisi ve karakterleri silinsin mi? Bu geri alınamaz.`)) return;
    this.projectService.deleteSeries(d.series.id).subscribe({
      next: () => this.drafts.update(list => list.filter(x => x.series.id !== d.series.id)),
      error: err => this.replace(d.series.id, x => ({ ...x, message: this.errorText(err), error: true })),
    });
  }

  addCharacter(d: SeriesDraft): void {
    const name = d.newCharacter.trim();
    if (!name) return;
    this.projectService.addCharacter(d.series.id, { name, appearance: null, personality: null,
      voiceDescription: null }).subscribe({
      next: c => this.replace(d.series.id, x => ({ ...x, newCharacter: '', message: null,
        characters: [...x.characters, this.characterDraft(c, `Etiket: [${c.tag}]. Görünüş, kişilik ve ses tarifini yaz.`)] })),
      error: err => this.replace(d.series.id, x => ({ ...x, message: this.errorText(err), error: true })),
    });
  }

  characterDirty(c: CharacterDraft): boolean {
    const norm = (v: string | null) => (v ?? '').trim();
    return norm(c.input.name) !== c.character.name || norm(c.input.appearance) !== norm(c.character.appearance)
      || norm(c.input.personality) !== norm(c.character.personality)
      || norm(c.input.voiceDescription) !== norm(c.character.voiceDescription);
  }

  saveCharacter(d: SeriesDraft, c: CharacterDraft): void {
    const input: CharacterInput = { name: c.input.name.trim(), appearance: c.input.appearance,
      personality: c.input.personality, voiceDescription: c.input.voiceDescription };
    this.projectService.updateCharacter(c.character.id, input).subscribe({
      next: saved => this.setCharacter(d, c.character.id, this.characterDraft(saved, 'Kaydedildi.', c)),
      error: err => this.setCharacter(d, c.character.id, { ...c, message: this.errorText(err), error: true }),
    });
  }

  deleteCharacter(d: SeriesDraft, c: CharacterDraft): void {
    if (!confirm(`${c.character.name} silinsin mi? Senaryolardaki [${c.character.tag}] replikleri karaktersiz kalır.`)) return;
    this.projectService.deleteCharacter(c.character.id).subscribe({
      next: () => this.replace(d.series.id, x => ({ ...x,
        characters: x.characters.filter(y => y.character.id !== c.character.id) })),
      error: err => this.setCharacter(d, c.character.id, { ...c, message: this.errorText(err), error: true }),
    });
  }

  private setCharacter(d: SeriesDraft, id: number, next: CharacterDraft): void {
    this.replace(d.series.id, x => ({ ...x, characters: x.characters.map(y => y.character.id === id ? next : y) }));
  }

  private errorText(err: HttpErrorResponse): string {
    return err.error?.message ?? 'İşlem tamamlanamadı. Backend çalışıyor mu?';
  }
}
