package com.curiosity.agent_backend.agent;

import java.util.List;

public interface AgentGateway {
    /** Kanal profili (boş alanlar agent'ta Curiosity varsayılanını alır). */
    record ChannelProfile(String name, String description, String tone, String review, String visualRules,
                          String visualStyle, String thumbnailStyle, Boolean questionEnding) {
        public static ChannelProfile from(com.curiosity.agent_backend.domain.Channel channel) {
            if (channel == null) return new ChannelProfile(null, null, null, null, null, null, null, null);
            return new ChannelProfile(channel.getName(), channel.getDescription(), channel.getTone(),
                    channel.getReview(), channel.getVisualRules(), channel.getVisualStyle(),
                    channel.getThumbnailStyle(), channel.getQuestionEnding());
        }
    }
    record Ping(String message) {}
    record Analysis(int wordCount, int sentenceCount, int longSentenceCount) {}
    // Python tarafındaki LLM kullanım özeti (hangi model, ücretli API kullanıldı mı)
    record Llm(List<String> providers, boolean paid, int paidCalls, Double costUsd) {}
    // Uzun videodan türetilen Short'un kaynağı (normal projede null)
    record ScriptSource(String script, String angle, String hook) {}
    // Editör reddettiyse: reddedilen versiyon + notları; senaryo bunlara göre yeniden yazılır
    record ScriptRevision(String previousScript, List<String> notes) {}
    record ShortIdea(String title, String hook, String angle) {}
    record ShortIdeas(List<ShortIdea> ideas, Llm llm) {}
    // attemptErrors: kod kontrolünden geçemeyen her denemenin hataları (adım logu için)
    record Script(String topic, String script, boolean valid, int attempts, List<String> errors, Analysis analysis, Llm llm,
                  List<List<String>> attemptErrors) {}
    record Review(boolean approved, String verdict, List<String> issues, List<String> hardErrors, Llm llm) {}
    record Split(List<String> parts, int partCount, String mode) {}
    // Bölüm başına görsel komutları: prompts.get(bölüm).get(sıra)
    record Prompts(List<List<String>> prompts, Llm llm) {}
    record Media(String file) {}
    // Hızlı kesim: kodun böldüğü vuruş metni + modelin seçtiği görsel (source: ai | stock)
    record Beat(String text, String source, String prompt, String query) {}
    record BeatPlan(List<List<Beat>> beats, Llm llm) {}
    // Pexels'ten indirilen gerçek fotoğraf (önbellekten geldiyse stockId/credit null)
    record StockImage(String file, String stockId, String credit) {}
    // YouTube metadata: model yazar, Python kodu doğrular; zaman damgaları ses sürelerinden
    record MetadataPart(String text, String audio) {}
    record Chapter(double start, String label, String title) {}
    record Metadata(boolean valid, int attempts, List<String> errors, List<String> titles, String title,
                    String description, List<String> tags, List<String> hashtags, List<Chapter> chapters, Llm llm) {}
    // Kapak: 3 aday, her biri yazı + vurgu satırı + yazı tarafı
    record ThumbnailCandidate(String file, List<String> lines, int accent, String side) {}
    record Thumbnails(boolean valid, int attempts, List<String> errors, List<ThumbnailCandidate> candidates,
                      String font, Llm llm) {}
    // Yayın öncesi kalite kontrolü (video/kapak dosyaları YouTube'un beklediği gibi mi)
    record PackageCheck(boolean ok, List<String> problems) {}
    // Kurgu: part'lar sırayla (ses + görsel) -> final video
    // text: Short altyazısı için anlatım metni
    // images: bölümün sesi boyunca sırayla gösterilecek görseller
    record RenderPart(String audio, List<String> images, String text) {}
    record RenderJob(List<RenderPart> parts, String outputFile, String workDir, int width, int height,
                     String brandDir, String musicDir, long seed, String format) {}
    record Rendered(String file, double durationSeconds, int scenes, int renderedScenes,
                    String encoder, String music, boolean outro, int captions,
                    String captionTiming, // altyazı zamanı: whisper | kısmen whisper | tahmini
                    String captionDevice) {} // Whisper nerede çalıştı: cuda | cpu

    Ping ping();
    // Bölüm metinlerini vuruşlara böler, her vuruşa görsel türü + komut/sorgu
    BeatPlan planBeats(String topic, List<String> parts, ChannelProfile channel, boolean allowPaidApi);
    // Sorguya uygun, bu videoda kullanılmamış (exclude) dikey fotoğraf -> part-{index}-{slot}.jpg
    StockImage stockImage(String query, String outputDir, int index, int slot, List<String> exclude, String cachedFile);
    // Kanal profilinin varsayılan metinleri (Curiosity); Ayarlar ekranında gösterilir
    java.util.Map<String, Object> profileDefaults();
    // allowPaidApi: kullanıcı ücretli API'ye onay verdi mi (vermediyse sadece abonelikler)
    // format: LONG | SHORT (VideoFormat adı); Short'ta uzunluk, sahne hızı, dikey görsel değişir
    Script generateScript(String topic, String format, ScriptSource source, ScriptRevision revision,
                          ChannelProfile channel, boolean allowPaidApi);
    // Uzun senaryodan ayrı Short olacak anlar (başlık, kanca, açı)
    ShortIdeas shortIdeas(String topic, String script, ChannelProfile channel, boolean allowPaidApi);
    Review reviewScript(String topic, String script, String format, ChannelProfile channel, boolean allowPaidApi);
    Split splitScript(String script, String format);
    Prompts generateImagePrompts(String topic, List<String> parts, String format, int perPart, ChannelProfile channel,
                                 boolean allowPaidApi);
    Media generateTts(String text, String speakerWav, String outputDir, int index, String cachedFile);
    // index: bölüm, slot: bölümdeki görsel sırası (dosya: part-{index}-{slot}.jpg)
    Media generateImage(String prompt, String outputDir, int index, String cachedFile, String format, int slot,
                        ChannelProfile channel);
    Rendered render(RenderJob job);
    PackageCheck inspectPackage(String video, String thumbnail, int width, int height, String format);
    Thumbnails generateThumbnails(String topic, String title, List<String> parts, String outputDir,
                                  String fontsDir, String format, ChannelProfile channel, boolean allowPaidApi);
    Metadata generateMetadata(String topic, List<MetadataPart> parts, String format, ChannelProfile channel,
                              boolean allowPaidApi);
}
