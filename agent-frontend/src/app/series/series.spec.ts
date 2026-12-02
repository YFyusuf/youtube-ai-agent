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
});
