package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.web.client.RestClientResponseException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class FastApiAgentAdapterTest {
    @Test void deserializesAgentJsonAndHidesRemoteErrorBody(CapturedOutput output) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var upgrade = new java.util.concurrent.atomic.AtomicReference<String>();
        var received = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/agent/script", exchange -> {
            // uvicorn "Upgrade: h2c" isteğinde gövdeyi kaybeder: istek düz HTTP/1.1 olmalı
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = """
                    {"topic":"topic","script":"A.","valid":true,"attempts":2,"errors":[],
                     "analysis":{"wordCount":1,"sentenceCount":1,"longSentenceCount":0}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/agent/image", exchange -> {
            exchange.sendResponseHeaders(502, 0);
            exchange.getResponseBody().write("private details".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.createContext("/agent/review", exchange -> {
            exchange.sendResponseHeaders(402, 0);
            exchange.getResponseBody().write("{\"detail\":{\"code\":\"PAID_API_APPROVAL_REQUIRED\"}}".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.createContext("/agent/render", exchange -> {
            byte[] body = "{\"detail\":\"Part 2: görsel dosyası yok (part-02.jpg).\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(422, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        var tts = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/agent/tts", exchange -> {
            tts.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"file\":\"part-01.wav\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var agent = new FastApiAgentAdapter("http://127.0.0.1:" + server.getAddress().getPort());
            var script = agent.generateScript("topic", "LONG", null, null, null, false);
            assertEquals(2, script.attempts());
            assertNull(upgrade.get(), "HTTP/2 upgrade başlığı gönderilmemeli");
            assertTrue(received.get().contains("\"topic\":\"topic\""), received.get());
            assertEquals(1, script.analysis().wordCount());
            assertFalse(received.get().contains("\"series\""), "dizi dışı senaryoda series alanı gitmez");
            // Dizi bölümü: dizi ve karakterler agent'a gider (Python SeriesInfo)
            agent.generateEpisodeScript("topic", "LONG", null, null, null, new AgentGateway.SeriesInfo("S", "P", 2,
                    java.util.List.of(new AgentGateway.SeriesCharacterInfo("ELIAS", "Elias", null))), false);
            assertTrue(received.get().contains("\"series\":{\"name\":\"S\",\"premise\":\"P\",\"episode\":2"), received.get());
            assertTrue(received.get().contains("\"tag\":\"ELIAS\""), received.get());
            var failure = assertThrows(AgentException.class, () ->
                    agent.generateImage("PRIVATE-PROMPT", "/dir", 1, null, "LONG", 1, null));
            assertInstanceOf(RestClientResponseException.class, failure.getCause());
            assertFalse(failure.getMessage().contains("private details"));
            assertTrue(output.getAll().contains("operation=/agent/image status=502"));
            // Abonelikler tükenince ücretli API onayı ayrı hata olarak gelir
            assertThrows(AgentException.PaidApiApprovalRequired.class, () -> agent.reviewScript("t", "s", "LONG", null, false));
            // Kurgu hatasının sebebi kullanıcıya iletilir
            var renderFailure = assertThrows(AgentException.Rejected.class, () -> agent.render(
                    new AgentGateway.RenderJob(java.util.List.of(), "o.mp4", "w", 1920, 1080, null, null, 1, "LONG", "DOCUMENTARY", null, null, null)));
            assertTrue(renderFailure.getMessage().equals("Video kurgulanamadı: Part 2: görsel dosyası yok (part-02.jpg)."));
            assertFalse(output.getAll().contains("private details"));
            assertFalse(output.getAll().contains("PRIVATE-PROMPT"));
            // Ses motoru agent'a gider (Python "engine" alanını okur)
            assertEquals("part-01.wav", agent.generateTts("A.", "v.wav", "XTTS", "/dir", 1, null).file());
            assertTrue(tts.get().contains("\"engine\":\"XTTS\""), tts.get());
        } finally {
            server.stop(0);
        }
    }
}
