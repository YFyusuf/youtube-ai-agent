package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentException;
import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.StepType;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

// Ayrı/atılabilir PostgreSQL ile çalışır (bkz. PipelineIntegrationTest)
// Testler gerçek çalışma alanına (C:/CuriosityStudio) ve Drive arşivine asla dosya yazmasın
@SpringBootTest(properties = {"content.base-dir=${java.io.tmpdir}/curiosity-studio-test",
        "content.archive-dir=${java.io.tmpdir}/curiosity-archive-test"})
@EnabledIfEnvironmentVariable(named = "PIPELINE_TEST_POSTGRES", matches = "true")
class ShortDerivationIntegrationTest {
    @Autowired ShortDerivationService shorts;
    @Autowired VideoProjectService projects;
    @Autowired PipelineService pipeline;
    @Autowired PipelineState state;
    @MockitoBean AgentGateway agent;

    @Autowired com.curiosity.agent_backend.repository.ChannelRepository channelRepository;

    // Varsayılan kanalın profili (handler'lar bunu agent'a iletir)
    private AgentGateway.ChannelProfile profile() {
        return AgentGateway.ChannelProfile.from(channelRepository.findBySlug("curiosity-of-things").orElseThrow());
    }

    private static final String LONG_SCRIPT = "The family counted the knocks. Nobody explained them. Why?";
    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    private VideoProject longWithScript() {
        var project = projects.createProject("Knocks " + tag, "knocks-" + tag, null, null);
        state.storeGeneratedScript(project.getId(), LONG_SCRIPT);
        return project;
    }

    private AgentGateway.ShortIdea idea(int n) {
        return new AgentGateway.ShortIdea("The Knock " + tag + " " + n, "Something knocked " + n + " times.",
                "Duvardaki vuruşların sayıldığı an " + n);
    }

    private static Long stepId(VideoProject project, StepType type) {
        return project.getSteps().stream().filter(s -> s.getType() == type).findFirst().orElseThrow().getId();
    }

    @Test void ideasAreSavedAndAChosenIdeaBecomesALinkedShortWhoseScriptUsesTheSource() {
        var source = longWithScript();
        when(agent.shortIdeas("Knocks " + tag, LONG_SCRIPT, profile(), false)).thenReturn(new AgentGateway.ShortIdeas(
                List.of(idea(1), idea(2), idea(3)), new AgentGateway.Llm(List.of("claude-cli"), false, 0, null)));

        var ideas = shorts.generateIdeas(source.getId(), false);
        assertEquals(3, ideas.ideas().size());
        assertTrue(ideas.llm().contains("claude-cli"), ideas.llm());
        // Sayfa yenilense de fikirler kaybolmaz
        assertEquals(ideas.ideas(), shorts.savedIdeas(source.getId()));

        var chosen = ideas.ideas().getFirst();
        var first = shorts.createShort(source.getId(), chosen);
        var second = shorts.createShort(source.getId(), chosen);
        assertEquals(VideoFormat.SHORT, first.getFormat());
        assertEquals(source.getChannel().getId(), first.getChannel().getId());
        assertEquals(source.getId(), first.getSourceProjectId());
        assertEquals(chosen.title(), first.getTopic());
        // Aynı başlıktan ikinci Short ayrı klasör alır
        assertEquals("the-knock-" + tag + "-1", first.getFolderName());
        assertEquals("the-knock-" + tag + "-1-2", second.getFolderName());
        assertEquals(List.of(first.getId(), second.getId()),
                shorts.derivedShorts(source.getId()).stream().map(VideoProject::getId).toList());

        // SCRIPT adımı kaynak senaryo + seçilen an + kanca ile yazar
        var expected = new AgentGateway.ScriptSource(LONG_SCRIPT, chosen.angle(), chosen.hook());
        when(agent.generateScript(chosen.title(), "SHORT", expected, null, profile(), false)).thenReturn(
                new AgentGateway.Script(chosen.title(), "Short. Why?", true, 1, List.of(), null, null, null));
        when(agent.reviewScript(chosen.title(), "Short. Why?", "SHORT", profile(), false)).thenReturn(
                new AgentGateway.Review(true, "OK", List.of(), List.of(), null));
        assertEquals(StepStatus.DONE, pipeline.runStep(stepId(first, StepType.SCRIPT)).getStatus());
        verify(agent).generateScript(chosen.title(), "SHORT", expected, null, profile(), false);
    }

    @Test void aShortCanBeOpenedInAnotherChannel() {
        var source = longWithScript();
        var tiktok = new com.curiosity.agent_backend.domain.Channel();
        tiktok.setSlug("kisa-" + tag);
        tiktok.setName("Kısa " + tag);
        tiktok.setVoiceFile("curiosity-narrator.wav");
        tiktok = channelRepository.save(tiktok);
        var idea = new ShortDerivationService.Idea("Clip " + tag, "Something knocked twice.", "Vuruşlar");

        var clip = shorts.createShort(source.getId(), idea, tiktok.getId());
        assertEquals(tiktok.getId(), clip.getChannel().getId());
        assertEquals(VideoFormat.SHORT, clip.getFormat());
        assertEquals(source.getId(), clip.getSourceProjectId());     // kaynağa bağlı kalır
        assertEquals(List.of(clip.getId()),
                shorts.derivedShorts(source.getId()).stream().map(VideoProject::getId).toList());
        // Kanal verilmezse kaynağın kanalı
        assertEquals(source.getChannel().getId(), shorts.createShort(source.getId(), idea, null).getChannel().getId());
        assertThrows(PipelineInputException.class, () -> shorts.createShort(source.getId(), idea, -1L));
    }

    @Test void onlyLongVideosWithAScriptCanBeDerivedAndPaidApiNeedsApproval() {
        var noScript = projects.createProject("Empty " + tag, "empty-" + tag, null, null);
        var idea = new ShortDerivationService.Idea("T", "A hook here.", "Bir an.");
        assertThrows(PipelineInputException.class, () -> shorts.createShort(noScript.getId(), idea));
        var aShort = projects.createProject("Short " + tag, "short-" + tag, null, VideoFormat.SHORT);
        assertThrows(PipelineInputException.class, () -> shorts.generateIdeas(aShort.getId(), false));
        var source = longWithScript();
        assertThrows(PipelineInputException.class,
                () -> shorts.createShort(source.getId(), new ShortDerivationService.Idea(" ", "h", "a")));

        // Abonelikler yetmedi: ücretli API kendiliğinden çağrılmaz, hiçbir şey kaydedilmez
        when(agent.shortIdeas(anyString(), anyString(), any(), eq(false))).thenThrow(new AgentException.PaidApiApprovalRequired(null));
        assertThrows(AgentException.PaidApiApprovalRequired.class, () -> shorts.generateIdeas(source.getId(), false));
        verify(agent, never()).shortIdeas(anyString(), anyString(), any(), eq(true));
        assertEquals(List.of(), shorts.savedIdeas(source.getId()));
    }
}
