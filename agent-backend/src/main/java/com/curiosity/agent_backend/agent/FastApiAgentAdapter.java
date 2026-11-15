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
import java.util.Map;

@Service
public class FastApiAgentAdapter implements AgentGateway {

    private static final Logger log = LoggerFactory.getLogger(FastApiAgentAdapter.class);
    private final RestClient restClient;

    public FastApiAgentAdapter(@Value("${agent.base-url}") String baseUrl) {
        // Uzun işler var: Gemini + validate döngüsü dakikalar,
        // XTTS model yüklemesi ilk istekte daha da uzun sürebilir.
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMinutes(10));

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Override
    public Ping ping() {
        return request("/ping", () -> restClient.get()
                .uri("/ping")
                .retrieve()
                .body(Ping.class));
    }

    @Override
    public Script generateScript(String topic) {
        return request("/agent/script", () -> restClient.post()
                .uri("/agent/script")
                .body(Map.of("topic", topic))
                .retrieve()
                .body(Script.class));
    }

    @Override
    public Review reviewScript(String topic, String script) {
        return request("/agent/review", () -> restClient.post()
                .uri("/agent/review")
                .body(Map.of("topic", topic, "script", script))
                .retrieve()
                .body(Review.class));
    }

    @Override
    public Split splitScript(String script) {
        return request("/agent/split", () -> restClient.post()
                .uri("/agent/split")
                .body(Map.of("script", script))
                .retrieve()
                .body(Split.class));
    }

    @Override
    public Prompts generateImagePrompts(String topic, List<String> parts) {
        return request("/agent/image-prompts", () -> restClient.post()
                .uri("/agent/image-prompts")
                .body(Map.of("topic", topic, "parts", parts))
                .retrieve()
                .body(Prompts.class));
    }

    @Override
    public Media generateTts(String text, String outputDir, int index, String cachedFile) {
        return request("/agent/tts", () -> restClient.post()
                .uri("/agent/tts")
                .body(new TtsRequest(text, outputDir, index, cachedFile))
                .retrieve()
                .body(Media.class));
    }

    @Override
    public Media generateImage(String prompt, String outputDir, int index, String cachedFile) {
        return request("/agent/image", () -> restClient.post()
                .uri("/agent/image")
                .body(new ImageRequest(prompt, outputDir, index, cachedFile))
                .retrieve()
                .body(Media.class));
    }

    private record TtsRequest(String text, String outputDir, int index, String cachedFile) {}
    private record ImageRequest(String prompt, String outputDir, int index, String cachedFile) {}

    private static <T> T request(String operation, Supplier<T> call) {
        try {
            T result = call.get();
            if (result == null) throw new AgentException();
            return result;
        } catch (RestClientException ex) {
            int status = ex instanceof RestClientResponseException response ? response.getStatusCode().value() : 0;
            log.warn("Agent request failed operation={} status={} exception={}", operation, status, ex.getClass().getSimpleName());
            throw new AgentException(ex);
        }
    }
}
