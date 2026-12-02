package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.ScriptPart;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Bölümün gerilim anları (ScriptPart.cues JSON). Plan VOICE'ta yapılır; zamanlar duraklamalı
 * seslendirmeden gelir. time null olan an, sesi henüz o anla üretilmemiş demektir.
 */
final class PartCues {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final String NONE = "[]";

    record Cue(int sentence, String sound, double pause, Double time) {}

    private PartCues() {
    }

    static boolean planned(ScriptPart part) {
        return part.getCues() != null;
    }

    static List<Cue> of(ScriptPart part) {
        var value = part.getCues();
        if (value == null || value.isBlank()) return List.of();
        try {
            return JSON.readValue(value, new TypeReference<List<Cue>>() {});
        } catch (RuntimeException ex) {
            return List.of();   // bozuk kayıt: an yokmuş gibi davran (seslendirme durmasın)
        }
    }

    static void set(ScriptPart part, List<Cue> cues) {
        part.setCues(cues.isEmpty() ? NONE : JSON.writeValueAsString(cues));
    }

    /** Sesi bu anlarla üretilmiş mi (her anın zamanı var mı). */
    static boolean timed(ScriptPart part) {
        return of(part).stream().allMatch(c -> c.time() != null);
    }

    /** Planı bölüme yaz: zamanlar boş (ses yeniden üretilecek). */
    static void plan(ScriptPart part, List<AgentGateway.CueSpot> spots, double pause) {
        var cues = new ArrayList<Cue>();
        for (var s : spots == null ? List.<AgentGateway.CueSpot>of() : spots)
            cues.add(new Cue(s.sentence(), s.sound(), pause, null));
        set(part, cues);
    }

    /** Duraklamalı seslendirmenin verdiği zamanları anlara işle. */
    static void timeAll(ScriptPart part, List<Double> times) {
        var cues = of(part);
        var timed = new ArrayList<Cue>();
        for (int i = 0; i < cues.size(); i++) {
            var c = cues.get(i);
            timed.add(new Cue(c.sentence(), c.sound(), c.pause(), times != null && i < times.size() ? times.get(i) : null));
        }
        set(part, timed);
    }

    static List<AgentGateway.RenderCue> forRender(ScriptPart part) {
        return of(part).stream().filter(c -> c.time() != null)
                .map(c -> new AgentGateway.RenderCue(c.time(), c.sound(), c.pause())).toList();
    }
}
