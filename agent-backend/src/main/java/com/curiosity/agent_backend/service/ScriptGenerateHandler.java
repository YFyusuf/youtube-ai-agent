package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoProject;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.repository.SeriesCharacterRepository;
import com.curiosity.agent_backend.repository.SeriesRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** SCRIPT adımı: üret → kodla doğrula → editör incelemesi; editör reddederse notlarıyla bir kez yeniden yaz. */
@Component
class ScriptGenerateHandler implements PipelineStepHandler {
    // Editör reddederse notlarıyla kaç tur yazılır (1 ilk yazım + 1 yeniden yazım)
    static final int REVIEW_ROUNDS = 2;

    private final AgentGateway agent;
    private final PipelineState state;
    private final VideoProjectRepository projects;
    private final SeriesRepository series;
    private final SeriesCharacterRepository characters;

    ScriptGenerateHandler(AgentGateway agent, PipelineState state, VideoProjectRepository projects,
                          SeriesRepository series, SeriesCharacterRepository characters) {
        this.agent = agent;
        this.state = state;
        this.projects = projects;
        this.series = series;
        this.characters = characters;
    }

    // Dizi bölümüyse dizinin dünyası ve karakterleri (yoksa null: normal senaryo)
    private AgentGateway.SeriesInfo seriesOf(VideoProject project) {
        if (project.getSeriesId() == null) return null;
        var owner = series.findById(project.getSeriesId()).orElse(null);
        if (owner == null) return null;
        var cast = characters.findBySeriesIdOrderByOrderIndexAscIdAsc(owner.getId()).stream()
                .map(c -> new AgentGateway.SeriesCharacterInfo(c.getTag(), c.getName(), c.getPersonality())).toList();
        return new AgentGateway.SeriesInfo(owner.getName(), owner.getPremise(), project.getEpisodeNumber(), cast,
                owner.getDialogueShare());
    }

    @Override
    public StepType supportedType() {
        return StepType.SCRIPT;
    }

    @Override
    public Result execute(VideoProject project, RunOptions options) {
        AgentGateway.ScriptSource source = null;
        if (project.getSourceProjectId() != null) {
            // Uzun videodan türetilen Short: kaynak senaryodan, seçilen ana odaklanarak yazılır
            var origin = projects.findById(project.getSourceProjectId()).orElse(null);
            if (origin == null || origin.getRawScript() == null || origin.getRawScript().isBlank())
                return Result.failed("Kaynak uzun videonun senaryosu bulunamadı.");
            source = new AgentGateway.ScriptSource(origin.getRawScript(), project.getShortAngle(), project.getShortHook());
        }
        var log = new StringBuilder();
        var profile = AgentGateway.ChannelProfile.from(project.getChannel());
        var episode = seriesOf(project);
        if (episode != null)
            log.append("Dizi: ").append(episode.name()).append(", ").append(project.getEpisodeNumber())
                    .append(". bölüm, ").append(episode.characters().size()).append(" karakter.\n");
        AgentGateway.ScriptRevision revision = null;
        // Tur 1: yaz + incele. Editör reddederse tur 2: notlarıyla bir kez yeniden yaz + incele.
        for (int round = 1; round <= REVIEW_ROUNDS; round++) {
            var response = episode == null
                    ? agent.generateScript(project.getTopic(), project.getFormat().name(), source, revision,
                            profile, options.allowPaidApi())
                    : agent.generateEpisodeScript(project.getTopic(), project.getFormat().name(), source, revision,
                            profile, episode, options.allowPaidApi());
            if (response.script() == null || response.script().isBlank()) throw new AgentException();
            state.storeGeneratedScript(project.getId(), response.script());
            if (round > 1) log.append("\n\n--- Editör notlarıyla yeniden yazıldı (tur ").append(round).append(") ---\n");
            log.append(attemptsText(response.attemptErrors()));
            // Kurallara uymayan senaryo incelemeye gönderilmez (boşa model çağrısı olmasın)
            if (!response.valid())
                return Result.failed(log + "Senaryo doğrulanamadı.\n" + String.join("\n", response.errors())
                        + LlmUsageText.line(response.llm()));

            var review = episode == null
                    ? agent.reviewScript(project.getTopic(), response.script(), project.getFormat().name(),
                            profile, options.allowPaidApi())
                    : agent.reviewEpisodeScript(project.getTopic(), response.script(), project.getFormat().name(),
                            profile, episode, options.allowPaidApi());
            log.append("Senaryo doğrulandı (").append(response.attempts()).append(" deneme, ")
                    .append(response.script().length()).append(" karakter).").append(LlmUsageText.line(response.llm()))
                    .append("\n\n").append(reviewText(review));
            if (review.approved()) return Result.done(log.toString());
            var notes = new ArrayList<String>(review.hardErrors());
            notes.addAll(review.issues());
            if (notes.isEmpty()) notes.add(review.verdict());
            revision = new AgentGateway.ScriptRevision(response.script(), notes);
        }
        return Result.failed(log.toString());
    }

    // Kod kontrolünden geçemeyen denemeler: hangi kurala takıldığı görünsün
    private static String attemptsText(List<List<String>> attemptErrors) {
        if (attemptErrors == null || attemptErrors.isEmpty()) return "";
        var text = new StringBuilder();
        for (int i = 0; i < attemptErrors.size(); i++)
            text.append("Deneme ").append(i + 1).append(" kurala takıldı: ")
                    .append(String.join(" | ", attemptErrors.get(i))).append("\n");
        return text.append("\n").toString();
    }

    private static String reviewText(AgentGateway.Review review) {
        String text = (review.approved() ? "Editör onayladı: " : "Editör onaylamadı: ") + review.verdict();
        if (!review.hardErrors().isEmpty()) text += "\n\nKural ihlalleri:\n" + String.join("\n", review.hardErrors());
        if (!review.issues().isEmpty()) text += "\n\nNotlar:\n" + String.join("\n", review.issues());
        return text + LlmUsageText.line(review.llm());
    }
}
