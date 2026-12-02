// Adımların ve durumların arayüzdeki Türkçe adları (proje sayfası + galeri ortak kullanır)
export const STEP_LABELS: Record<string, string> = {
  SCRIPT: 'Senaryo', SPLIT: "Part'lara bölme", VISUAL_PROMPTS: "Görsel prompt'ları",
  VOICE: 'Seslendirme', IMAGES: 'Görseller', RENDER: 'Video kurgusu',
  METADATA: 'Başlık ve açıklama', THUMBNAIL: 'Kapak görseli', PUBLISH: 'Yayın', ARCHIVE: 'Arşiv',
};

export const STATUS_LABELS: Record<string, string> = {
  PENDING: 'Bekliyor', RUNNING: 'Çalışıyor', DONE: 'Bitti', FAILED: 'Hata', SKIPPED: 'Atlandı',
  WAITING: 'Seni bekliyor',
};

// Kanalın içerik türü (Ayarlar + yeni video kartları)
export const CONTENT_TYPE_LABELS: Record<'DOCUMENTARY' | 'SERIES', string> = {
  DOCUMENTARY: 'Belgesel', SERIES: 'Dizi',
};

export function stepLabel(type: string | null | undefined): string {
  return type ? STEP_LABELS[type] ?? type : '';
}
