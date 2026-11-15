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
        server.createContext("/agent/script", exchange -> {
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
        server.start();
        try {
            var agent = new FastApiAgentAdapter("http://127.0.0.1:" + server.getAddress().getPort());
            var script = agent.generateScript("topic");
            assertEquals(2, script.attempts());
            assertEquals(1, script.analysis().wordCount());
            var failure = assertThrows(AgentException.class, () ->
                    agent.generateImage("PRIVATE-PROMPT", "/dir", 1, null));
            assertInstanceOf(RestClientResponseException.class, failure.getCause());
            assertFalse(failure.getMessage().contains("private details"));
            assertTrue(output.getAll().contains("operation=/agent/image status=502"));
            assertFalse(output.getAll().contains("private details"));
            assertFalse(output.getAll().contains("PRIVATE-PROMPT"));
        } finally {
            server.stop(0);
        }
    }
}
