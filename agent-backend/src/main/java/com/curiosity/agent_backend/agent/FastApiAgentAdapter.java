package com.curiosity.agent_backend.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.web.client.RestClientException;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@Service
public class FastApiAgentAdapter implements AgentGateway {

    private static final Logger log = LoggerFactory.getLogger(FastApiAgentAdapter.class);
    // Dil modeli zincirini kullanan uçlar
    private static final Set<String> LLM_OPERATIONS =
            Set.of("/agent/script", "/agent/short-ideas", "/agent/beats", "/agent/review", "/agent/image-prompts", "/agent/metadata", "/agent/thumbnail");
    // 422 ile dönen sebebi kullanıcıya iletilen uçlar (eksik dosya, fal.ai hatası vb.)
    private static final Map<String, String> REJECTION_PREFIX = Map.of(
            "/agent/render", "Video kurgulanamadı: ",
            "/agent/image", "Görsel üretilemedi: ",
            "/agent/stock-image", "Gerçek fotoğraf alınamadı: ",
            "/agent/beats", "Vuruş planı üretilemedi: ",
            "/agent/short-ideas", "Short fikri üretilemedi: ",
            "/agent/thumbnail", "Kapak üretilemedi: ",
            "/agent/metadata", "Metadata üretilemedi: ");
    private final RestClient restClient;
    // Kurgu 15 dk'lık bir videoda 10 dk'yı geçebilir: ayrı, uzun zaman aşımlı istemci
    private final RestClient renderClient;

    public FastApiAgentAdapter(@Value("${agent.base-url}") String baseUrl) {
        // Uzun işler var: LLM + validate döngüsü dakikalar,
        // XTTS model yüklemesi ilk istekte daha da uzun sürebilir.
        this.restClient = client(baseUrl, Duration.ofMinutes(10));
        this.renderClient = client(baseUrl, Duration.ofHours(2));
    }

    private static RestClient client(String baseUrl, Duration readTimeout) {
        // HTTP/1.1 şart: JDK istemcisi varsayılan olarak "Upgrade: h2c" ile HTTP/2'ye geçmeyi
        // dener; uvicorn bunu desteklemez ve istek gövdesini kaybeder (FastAPI 422 "body missing")
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Override
    public Map<String, Object> profileDefaults() {
        return request("/agent/profile-defaults", () -> restClient.get()
                .uri("/agent/profile-defaults")
                .retrieve()
                .body(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {}));
    }

    @Override
    public BeatPlan planBeats(String topic, List<String> parts, ChannelProfile channel, boolean allowPaidApi) {
        return request("/agent/beats", () -> restClient.post()
                .uri("/agent/beats")
                .body(withChannel(Map.of("topic", topic, "parts", parts, "allowPaidApi", allowPaidApi), channel))
                .retrieve()
                .body(BeatPlan.class));
    }

    @Override
    public StockImage stockImage(String query, String outputDir, int index, int slot, List<String> exclude,
                                 String cachedFile) {
        var body = new HashMap<String, Object>(); // cachedFile null olabilir
        body.put("query", query);
        body.put("outputDir", outputDir);
        body.put("index", index);
        body.put("slot", slot);
        body.put("exclude", exclude);
        body.put("cachedFile", cachedFile);
        return request("/agent/stock-image", () -> restClient.post()
                .uri("/agent/stock-image")
                .body(body)
                .retrieve()
                .body(StockImage.class));
    }

    @Override
    public Ping ping() {
        return request("/ping", () -> restClient.get()
                .uri("/ping")
                .retrieve()
                .body(Ping.class));
    }

    @Override
    public Script generateScript(String topic, String format, ScriptSource source, ScriptRevision revision,
                                 ChannelProfile channel, boolean allowPaidApi) {
        var body = new HashMap<String, Object>(); // kaynak alanları null olabilir
        body.put("topic", topic);
        body.put("format", format);
        body.put("channel", channel);
        body.put("allowPaidApi", allowPaidApi);
        if (source != null) {
            body.put("sourceScript", source.script());
            body.put("angle", source.angle());
            body.put("hook", source.hook());
        }
        if (revision != null) {
            body.put("previousScript", revision.previousScript());
            body.put("reviewNotes", revision.notes());
        }
        return request("/agent/script", () -> restClient.post()
                .uri("/agent/script")
                .body(body)
                .retrieve()
                .body(Script.class));
    }

    @Override
    public ShortIdeas shortIdeas(String topic, String script, ChannelProfile channel, boolean allowPaidApi) {
        return request("/agent/short-ideas", () -> restClient.post()
                .uri("/agent/short-ideas")
                .body(withChannel(Map.of("topic", topic, "script", script, "allowPaidApi", allowPaidApi), channel))
                .retrieve()
                .body(ShortIdeas.class));
    }

    @Override
    public Review reviewScript(String topic, String script, String format, ChannelProfile channel,
                               boolean allowPaidApi) {
        return request("/agent/review", () -> restClient.post()
                .uri("/agent/review")
                .body(withChannel(Map.of("topic", topic, "script", script, "format", format,
                        "allowPaidApi", allowPaidApi), channel))
                .retrieve()
                .body(Review.class));
    }

    @Override
    public Split splitScript(String script, String format) {
        return request("/agent/split", () -> restClient.post()
                .uri("/agent/split")
                .body(Map.of("script", script, "format", format))
                .retrieve()
                .body(Split.class));
    }

    @Override
    public Prompts generateImagePrompts(String topic, List<String> parts, String format, int perPart,
                                        ChannelProfile channel, boolean allowPaidApi) {
        return request("/agent/image-prompts", () -> restClient.post()
                .uri("/agent/image-prompts")
                .body(withChannel(Map.of("topic", topic, "parts", parts, "format", format, "perPart", perPart,
                        "allowPaidApi", allowPaidApi), channel))
                .retrieve()
                .body(Prompts.class));
    }

    @Override
    public Media generateTts(String text, String speakerWav, String outputDir, int index, String cachedFile) {
        return request("/agent/tts", () -> restClient.post()
                .uri("/agent/tts")
                .body(new TtsRequest(text, speakerWav, outputDir, index, cachedFile))
                .retrieve()
                .body(Media.class));
    }

    @Override
    public Media generateImage(String prompt, String outputDir, int index, String cachedFile, String format,
                               int slot, ChannelProfile channel) {
        return request("/agent/image", () -> restClient.post()
                .uri("/agent/image")
                .body(new ImageRequest(prompt, outputDir, index, cachedFile, format, slot, channel))
                .retrieve()
                .body(Media.class));
    }

    @Override
    public Rendered render(RenderJob job) {
        return request("/agent/render", () -> renderClient.post()
                .uri("/agent/render")
                .body(job)
                .retrieve()
                .body(Rendered.class));
    }

    @Override
    public Metadata generateMetadata(String topic, List<MetadataPart> parts, String format, ChannelProfile channel,
                                     boolean allowPaidApi) {
        return request("/agent/metadata", () -> restClient.post()
                .uri("/agent/metadata")
                .body(withChannel(Map.of("topic", topic, "parts", parts, "format", format,
                        "allowPaidApi", allowPaidApi), channel))
                .retrieve()
                .body(Metadata.class));
    }

    @Override
    public Thumbnails generateThumbnails(String topic, String title, List<String> parts, String outputDir,
                                         String fontsDir, String format, ChannelProfile channel,
                                         boolean allowPaidApi) {
        var body = new HashMap<String, Object>(); // fontsDir null olabilir (Map.of null kabul etmez)
        body.put("topic", topic);
        body.put("title", title);
        body.put("parts", parts);
        body.put("outputDir", outputDir);
        body.put("fontsDir", fontsDir);
        body.put("format", format);
        body.put("channel", channel);
        body.put("allowPaidApi", allowPaidApi);
        return request("/agent/thumbnail", () -> restClient.post()
                .uri("/agent/thumbnail")
                .body(body)
                .retrieve()
                .body(Thumbnails.class));
    }

    @Override
    public PackageCheck inspectPackage(String video, String thumbnail, int width, int height, String format) {
        return request("/agent/inspect", () -> restClient.post()
                .uri("/agent/inspect")
                .body(Map.of("video", video, "thumbnail", thumbnail, "width", width, "height", height, "format", format))
                .retrieve()
                .body(PackageCheck.class));
    }

    private record TtsRequest(String text, String speakerWav, String outputDir, int index, String cachedFile) {}
    private record ImageRequest(String prompt, String outputDir, int index, String cachedFile, String format,
                                int slot, ChannelProfile channel) {}

    // Map.of null kabul etmez; profil (testlerde) null olabilir
    private static Map<String, Object> withChannel(Map<String, Object> body, ChannelProfile channel) {
        var copy = new HashMap<String, Object>(body);
        copy.put("channel", channel);
        return copy;
    }

    private record ErrorBody(Object detail) {}

    private static <T> T request(String operation, Supplier<T> call) {
        try {
            T result = call.get();
            if (result == null) throw new AgentException();
            return result;
        } catch (RestClientException ex) {
            int status = ex instanceof RestClientResponseException response ? response.getStatusCode().value() : 0;
            log.warn("Agent request failed operation={} status={} exception={}", operation, status, ex.getClass().getSimpleName());
            if (status == 402) throw new AgentException.PaidApiApprovalRequired(ex);
            if (status == 503 && LLM_OPERATIONS.contains(operation)) throw new AgentException.LlmUnavailable(ex);
            // Kurgu hatası: agent'ın kendi yazdığı sebep (eksik dosya, ffmpeg hatası) adım loguna gider
            if (status == 422 && REJECTION_PREFIX.containsKey(operation)
                    && ex instanceof RestClientResponseException response) {
                var body = response.getResponseBodyAs(ErrorBody.class);
                if (body != null && body.detail() instanceof String reason)
                    throw new AgentException.Rejected(REJECTION_PREFIX.get(operation) + reason, ex);
            }
            throw new AgentException(ex);
        }
    }
}
