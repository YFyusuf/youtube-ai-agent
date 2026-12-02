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
    // Dizi bölümünün senaryo bilgisi (agent-python main.SeriesInfo)
    record SeriesCharacterInfo(String tag, String name, String personality) {}
    record SeriesInfo(String name, String premise, Integer episode, List<SeriesCharacterInfo> characters) {}
    // Onaylı karakter görseli (agent-python main.CharacterReference)
    record CharacterReference(String tag, String name, String image) {}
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
    // Gerilim anları: model seçer, Python kodu doğrular. sentence: bölüm içi cümle sırası (1'den)
    record CueSpot(int sentence, String sound) {}
    record CuePlan(List<List<CueSpot>> cues, double pauseSeconds, Llm llm) {}
    // Duraklamalı seslendirme: her anın sessizlik başlangıcı (sn, bölüm sesine göre)
    record Speech(String file, List<Double> cueTimes) {}
    // Kurguya giden gerilim anı: time (bölüm sesine göre sn), sound (tür), pause (sn; Short'ta 0)
    record RenderCue(double time, String sound, double pause) {}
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
    // beats: hızlı kesimde her görselin vuruş metni (görsellerle aynı sırada); yoksa null
    // cues: bölümün gerilim anları (yoksa boş)
    record RenderPart(String audio, List<String> images, String text, List<String> beats, List<RenderCue> cues) {}
    // editStyle: FAST ise görseller vuruşun ilk kelimesinde sert kesilir; aksi hâlde belgesel kurgusu
    record RenderJob(List<RenderPart> parts, String outputFile, String workDir, int width, int height,
                     String brandDir, String musicDir, long seed, String format, String editStyle,
                     String sfxDir,
                     String musicFile,   // kullanıcının seçtiği fon müziği (tam yol); null: müziksiz
                     String cueSfxDir) {} // gerilim sesleri kütüphanesi (assets/library/sfx)
    record Rendered(String file, double durationSeconds, int scenes, int renderedScenes,
                    String encoder, String music, boolean outro, int captions,
                    String captionTiming, // altyazı zamanı: whisper | kısmen whisper | tahmini
                    String captionDevice, // Whisper nerede çalıştı: cuda | cpu
                    String beatTiming, // hızlı kesim: whisper | kısmen whisper | tahmini | eşit; değilse null
                    int sfx,           // eklenen ses efekti sayısı (geçiş whoosh'ları + açılış vuruşu)
                    int cues) {}       // kurguya giren gerilim anı sayısı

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
    // Dizi bölümü: senaryo dizinin dünyası ve karakterleriyle, replikler [TAG]: "..." biçiminde yazılır ve denetlenir
    Script generateEpisodeScript(String topic, String format, ScriptSource source, ScriptRevision revision,
                                 ChannelProfile channel, SeriesInfo series, boolean allowPaidApi);
    Review reviewEpisodeScript(String topic, String script, String format, ChannelProfile channel, SeriesInfo series,
                               boolean allowPaidApi);
    Split splitScript(String script, String format);
    Prompts generateImagePrompts(String topic, List<String> parts, String format, int perPart, ChannelProfile channel,
                                 boolean allowPaidApi);
    // engine: VoiceEngine adı (QWEN | XTTS)
    Media generateTts(String text, String speakerWav, String engine, String outputDir, int index, String cachedFile);
    // Gerilim anlarında duraklamalı seslendirme: pauses = bölüm içi cümle sıraları
    Speech speakWithPauses(String text, String speakerWav, String engine, String outputDir, int index, String cachedFile,
                           List<Integer> pauses, double pauseSeconds);
    // Dizi bölümü, çok sesli: anlatım speakerWav ile, [ETİKET]: "..." replikleri voices'taki karakter sesiyle
    // (etiket → onaylı WAV). pauses boş olabilir (gerilim anı yok).
    Speech speakAs(String text, String speakerWav, String engine, java.util.Map<String, String> voices,
                   String outputDir, int index, String cachedFile, List<Integer> pauses, double pauseSeconds);
    // Gerilim anlarını planla (kütüphane boşsa model çağrılmaz, boş döner)
    CuePlan planCues(String topic, List<String> parts, String format, String sfxDir, ChannelProfile channel,
                     boolean allowPaidApi);
    // Dizi bölümü: komutlarda karakter [ETİKET] ile yazılır (cast: dizinin karakterleri)
    Prompts generateEpisodeImagePrompts(String topic, List<String> parts, String format, int perPart,
                                        ChannelProfile channel, List<SeriesCharacterInfo> cast, boolean allowPaidApi);
    // Dizi sahnesi: komutta [ETİKET] varsa onaylı karakter görselleri referans (Seedream), yoksa Flux
    Media generateSceneImage(String prompt, String outputDir, int index, String cachedFile, String format, int slot,
                             ChannelProfile channel, List<CharacterReference> characters);
    // index: bölüm, slot: bölümdeki görsel sırası (dosya: part-{index}-{slot}.jpg)
    Media generateImage(String prompt, String outputDir, int index, String cachedFile, String format, int slot,
                        ChannelProfile channel);
    // Dizi karakterinin referans görseli (Seedream); outputFile .jpg, agent oraya yazar
    Media characterImage(String name, String appearance, String outputFile, ChannelProfile channel);
    // Dizi karakterinin ses örneği: ses tarifinden (Qwen VoiceDesign); outputFile .wav
    Media characterVoice(String voiceDescription, String outputFile);
    Rendered render(RenderJob job);
    PackageCheck inspectPackage(String video, String thumbnail, int width, int height, String format);
    Thumbnails generateThumbnails(String topic, String title, List<String> parts, String outputDir,
                                  String fontsDir, String format, ChannelProfile channel, boolean allowPaidApi);
    Metadata generateMetadata(String topic, List<MetadataPart> parts, String format, ChannelProfile channel,
                              boolean allowPaidApi);
}
