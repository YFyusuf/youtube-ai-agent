package com.curiosity.agent_backend.agent;

import java.util.List;

public interface AgentGateway {
    record Ping(String message) {}
    record Analysis(int wordCount, int sentenceCount, int longSentenceCount) {}
    record Script(String topic, String script, boolean valid, int attempts, List<String> errors, Analysis analysis) {}
    record Review(boolean approved, String verdict, List<String> issues, List<String> hardErrors) {}
    record Split(List<String> parts, int partCount, String mode) {}
    record Prompts(List<String> prompts) {}
    record Media(String file) {}

    Ping ping();
    Script generateScript(String topic);
    Review reviewScript(String topic, String script);
    Split splitScript(String script);
    Prompts generateImagePrompts(String topic, List<String> parts);
    Media generateTts(String text, String outputDir, int index, String cachedFile);
    Media generateImage(String prompt, String outputDir, int index, String cachedFile);
}
