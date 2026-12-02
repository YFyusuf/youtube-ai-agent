import { ComponentFixture, TestBed } from '@angular/core/testing';

import { modeCards, VideoCreate } from './video-create';

describe('VideoCreate', () => {
  let component: VideoCreate;
  let fixture: ComponentFixture<VideoCreate>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [VideoCreate],
    }).compileComponents();

    fixture = TestBed.createComponent(VideoCreate);
    component = fixture.componentInstance;
    await fixture.whenStable();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });
});

describe('modeCards', () => {
  const channel = (id: number, name: string, contentType: 'DOCUMENTARY' | 'SERIES') => ({
    id, slug: name.toLowerCase(), name, voiceFile: 'v.wav', voiceEngine: 'QWEN' as const, contentType,
    profile: {} as never,
  });

  it('her kanal için uzun ve Short kartı üretir, türü ve formatı yazar', () => {
    const cards = modeCards([channel(1, 'Curiosity', 'DOCUMENTARY'), channel(2, 'Dizi', 'SERIES')]);
    expect(cards.map(c => c.key)).toEqual(['1-LONG', '1-SHORT', '2-LONG', '2-SHORT']);
    expect(cards[0].detail).toBe('Belgesel · Uzun video (16:9)');
    expect(cards[2].detail).toBe('Dizi · Bölüm (16:9)');
    expect(cards[3]).toMatchObject({ channelId: 2, format: 'SHORT', detail: 'Dizi · Short / Reels (9:16)' });
  });
});
