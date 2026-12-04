import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { SeriesPage } from './series';

describe('SeriesPage', () => {
  let component: SeriesPage;
  let fixture: ComponentFixture<SeriesPage>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [SeriesPage],
      providers: [provideRouter([])],
    }).compileComponents();

    fixture = TestBed.createComponent(SeriesPage);
    component = fixture.componentInstance;
    await fixture.whenStable();
  });

  it('sadece Dizi türündeki kanalları dizi eklemeye sunar', () => {
    const channel = (id: number, contentType: 'DOCUMENTARY' | 'SERIES') => ({ id, slug: `c${id}`, name: `C${id}`,
      voiceFile: 'v.wav', voiceEngine: 'QWEN' as const, contentType, profile: {} as never });
    component.channels.set([channel(1, 'DOCUMENTARY'), channel(2, 'SERIES')]);
    expect(component.seriesChannels().map(c => c.id)).toEqual([2]);
  });

  it('konuşma payı değişince kaydet açılır; boş kutu varsayılan sayılır', () => {
    const series = { id: 1, channelId: 2, channelName: 'Dizi', name: 'Before You Go', premise: null,
      dialogueShare: null, episodeCount: 0, characters: [] };
    const draft = { series, name: series.name, premise: '', dialogueShare: null as number | null, characters: [],
      newCharacter: '', message: null, error: false };
    expect(component.seriesDirty(draft)).toBe(false);
    expect(component.seriesDirty({ ...draft, dialogueShare: '' as never })).toBe(false);
    expect(component.seriesDirty({ ...draft, dialogueShare: 65 })).toBe(true);
  });
});
