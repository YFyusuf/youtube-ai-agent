import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { PartList } from './part-list';

describe('PartList', () => {
  let component: PartList;
  let fixture: ComponentFixture<PartList>;
  let http: HttpTestingController;

  const models = { defaultModel: 'LITE', models: [
    { key: 'LITE', label: 'Veo 3.1 Lite', perSecond: 0.03, clip4s: 0.12 },
    { key: 'FAST', label: 'Veo 3.1 Fast', perSecond: 0.08, clip4s: 0.32 },
  ], characterClip: { model: 'FAST', seconds: 8, cost: 0.64 } };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [PartList],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(PartList);
    component = fixture.componentInstance;
    fixture.componentRef.setInput('projectId', 7);
  });

  it('dizi bölümünde Veo modellerini fiyatıyla gösterir, varsayılan Lite ve en ucuz işaretli', () => {
    fixture.componentRef.setInput('series', true);
    fixture.detectChanges();
    http.expectOne(r => r.url.endsWith('/7/parts')).flush([]);
    http.expectOne(r => r.url.endsWith('/veo-models')).flush(models);
    expect(component.veoModel()).toBe('LITE');
    expect(component.veoOptionLabel(models.models[0])).toBe('Veo 3.1 Lite · ~$0,12 / 4 sn (en ucuz)');
    expect(component.veoOptionLabel(models.models[1])).toBe('Veo 3.1 Fast · ~$0,32 / 4 sn');
    component.chooseVeoModel('FAST');
    expect(component.chosenVeo()?.label).toBe('Veo 3.1 Fast');
  });

  it('karakterli sahnenin fiyatı sabit (kartlarla 8 sn), ortam sahnesi seçilen modelle', () => {
    fixture.componentRef.setInput('series', true);
    fixture.detectChanges();
    http.expectOne(r => r.url.endsWith('/7/parts')).flush([]);
    http.expectOne(r => r.url.endsWith('/veo-models')).flush(models);
    const image = (prompt: string) => ({ prompt } as never);
    expect(component.clipPriceLabel(image('[ADAM] and [CLARA] face each other'))).toBe('karakter kartlarıyla, 8 sn · ~$0,64');
    expect(component.clipPriceLabel(image('rain on a dark window'))).toBe('Veo 3.1 Lite · ~$0,12 / 4 sn (en ucuz)');
    expect(component.motionLabel({ motion: 'SPEECH' } as never)).toBe('konuşma · video');
  });

  it('ses görünümünde (Seslendirme adımı) Veo modelleri istenmez', () => {
    fixture.componentRef.setInput('series', true);
    fixture.componentRef.setInput('view', 'voice');
    fixture.detectChanges();
    http.expectOne(r => r.url.endsWith('/7/parts')).flush([]);
    http.expectNone(r => r.url.endsWith('/veo-models'));
  });

  it('dizi dışı projede Veo modelleri istenmez', () => {
    fixture.detectChanges();
    http.expectOne(r => r.url.endsWith('/7/parts')).flush([]);
    http.expectNone(r => r.url.endsWith('/veo-models'));
    expect(component.veoModels()).toEqual([]);
  });
});
