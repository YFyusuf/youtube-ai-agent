package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.agent.AgentGateway;
import com.curiosity.agent_backend.domain.Channel;
import com.curiosity.agent_backend.domain.PartImage;
import com.curiosity.agent_backend.domain.ScriptPart;
import com.curiosity.agent_backend.domain.StepStatus;
import com.curiosity.agent_backend.domain.VideoFormat;
import com.curiosity.agent_backend.domain.VideoProject;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Hızlı kesim: vuruş metinleri sadece FAST kanalın Short'unda kurguya gider. */
class RenderHandlerTest {
    private final AgentGateway agent = mock(AgentGateway.class);
    private final ScriptPartService parts = mock(ScriptPartService.class);
    private final OutputPaths paths = mock(OutputPaths.class);
    private final MusicService music = new MusicService(mock(com.curiosity.agent_backend.repository.VideoProjectRepository.class), paths);
    private final RenderHandler handler = new RenderHandler(agent, parts, paths, music);

    @Test void waitsForMusicChoiceEvenInAutoModeAndNeverRendersWithoutIt() {
        var project = project(VideoFormat.LONG, null);
        project.setMusicChoice(null);
        var part = part();
        when(parts.getParts(1L)).thenReturn(List.of(part));
        when(parts.imagesByPart(anyList())).thenReturn(Map.of(part.getId(), List.of(image("a.jpg", null))));
        var result = handler.execute(project, PipelineStepHandler.RunOptions.DEFAULT);
        assertEquals(StepStatus.WAITING, result.status());
        assertTrue(result.log().contains("Müzik seçimi bekleniyor"), result.log());
        verify(agent, never()).render(any());
    }

    @Test void chosenTrackComesFromTheLibraryAndNoneMeansSilence() {
        when(paths.musicLibraryDir()).thenReturn("C:/studio/assets/library/music");
        var project = project(VideoFormat.LONG, null);
        project.setMusicChoice("minimax-v2.5.mp3");
        var job = render(project, image("a.jpg", null));
        assertEquals("C:/studio/assets/library/music/minimax-v2.5.mp3", job.musicFile());
        assertNull(job.musicDir());                     // eski "klasörden rastgele" yolu kapalı
        var silent = project(VideoFormat.LONG, null);   // project() müziksiz seçili gelir
        assertNull(render(silent, image("a.jpg", null)).musicFile());
    }

    @Test void fastShortSendsBeatTextsAndEditStyle() {
        var job = render(project(VideoFormat.SHORT, "FAST"), image("a.jpg", "One two three."), image("b.jpg", "Four five six."));
        assertEquals("FAST", job.editStyle());
        assertEquals(List.of("One two three.", "Four five six."), job.parts().getFirst().beats());
    }

    @Test void documentaryShortAndLongVideosGetNoBeats() {
        var shortJob = render(project(VideoFormat.SHORT, null), image("a.jpg", null));
        assertEquals("DOCUMENTARY", shortJob.editStyle());
        assertNull(shortJob.parts().getFirst().beats());
        // FAST kanal bile olsa uzun video belgesel kurgusuyla
        var longJob = render(project(VideoFormat.LONG, "FAST"), image("a.jpg", "One two three."));
        assertEquals("DOCUMENTARY", longJob.editStyle());
        assertNull(longJob.parts().getFirst().beats());
    }

    @Test void seriesEpisodeIsCutOnItsScenesNeverFastEvenOnAFastChannel() {
        var episode = project(VideoFormat.SHORT, "FAST");
        episode.setSeriesId(5L);
        assertFalse(RenderHandler.isFastEdit(episode));
        var job = render(episode, image("a.jpg", "Rain fell."), image("b.jpg", "\"Then go.\""));
        assertEquals("SCENES", job.editStyle());
        assertEquals(List.of("Rain fell.", "\"Then go.\""), job.parts().getFirst().beats());
        // Uzun dizi bölümü de sahne kurgusuyla
        var longEpisode = project(VideoFormat.LONG, null);
        longEpisode.setSeriesId(5L);
        assertEquals("SCENES", render(longEpisode, image("a.jpg", "Rain fell.")).editStyle());
    }

    @Test void sceneClipsGoToTheRenderInImageOrder() {
        var episode = project(VideoFormat.SHORT, null);
        episode.setSeriesId(5L);
        var still = image("a.jpg", "Rain fell.");
        var moving = image("b.jpg", "\"Then go.\"");
        moving.setVideoFile("b-veo.mp4");
        assertEquals(java.util.Arrays.asList(null, "b-veo.mp4"), render(episode, still, moving).parts().getFirst().videos());
        // Klip yoksa alan hiç gitmez (kurgu eskisi gibi)
        assertNull(render(episode, image("c.jpg", "Rain fell.")).parts().getFirst().videos());
    }

    @Test void onlySeriesEpisodesEndWithTheToBeContinuedCard() {
        when(paths.fontsDir()).thenReturn("C:/studio/assets/fonts");
        var episode = project(VideoFormat.SHORT, null);
        episode.setSeriesId(5L);
        var job = render(episode, image("a.jpg", "Rain fell."));
        assertEquals("TO BE CONTINUED...", job.endCard());
        assertEquals("C:/studio/assets/fonts", job.fontsDir());
        assertNull(render(project(VideoFormat.SHORT, null), image("a.jpg", "Rain fell.")).endCard());

        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("v.mp4", 12.0, 1, 1, "libx264", null, false,
                3, "whisper", "cuda", "whisper", 0, 0, 0, "TO BE CONTINUED...", "impact-01.mp3"));
        var log = handler.execute(episode, PipelineStepHandler.RunOptions.DEFAULT).log();
        assertTrue(log.contains("Kapanış kartı: TO BE CONTINUED... (impact-01.mp3)"), log);
    }

    @Test void missingBeatTextFallsBackToEqualSplit() {
        var job = render(project(VideoFormat.SHORT, "FAST"), image("a.jpg", "One two three."), image("b.jpg", " "));
        assertEquals("FAST", job.editStyle());
        assertNull(job.parts().getFirst().beats());
    }

    @Test void logTellsHowCutsWereTimed() {
        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("v.mp4", 30.0, 12, 12, "libx264", null, false,
                20, "whisper", "cuda", "whisper", 13, 2));
        var part = part();
        when(parts.getParts(1L)).thenReturn(List.of(part));
        when(parts.imagesByPart(anyList())).thenReturn(Map.of(part.getId(), List.of(image("a.jpg", "One two."))));
        var result = handler.execute(project(VideoFormat.SHORT, "FAST"), PipelineStepHandler.RunOptions.DEFAULT);
        assertEquals(StepStatus.DONE, result.status());
        assertTrue(result.log().contains("Hızlı kesim: her görsel kendi vuruşunun ilk kelimesinde (Whisper)"), result.log());
        assertTrue(result.log().contains("Ses efekti: 13"), result.log());
    }

    private AgentGateway.RenderJob render(VideoProject project, PartImage... images) {
        var part = part();
        when(parts.getParts(1L)).thenReturn(List.of(part));
        when(parts.imagesByPart(anyList())).thenReturn(Map.of(part.getId(), List.of(images)));
        when(agent.render(any())).thenReturn(new AgentGateway.Rendered("v.mp4", 30.0, 2, 2, "libx264", null, false,
                0, null, null, null, 0, 0));
        handler.execute(project, PipelineStepHandler.RunOptions.DEFAULT);
        var captor = ArgumentCaptor.forClass(AgentGateway.RenderJob.class);
        verify(agent, atLeastOnce()).render(captor.capture());
        return captor.getValue();
    }

    private static VideoProject project(VideoFormat format, String editStyle) {
        var channel = new Channel();
        channel.setEditStyle(editStyle);
        var project = new VideoProject();
        project.setId(1L);
        project.setFormat(format);
        project.setMusicChoice(MusicService.NONE);
        project.setChannel(channel);
        return project;
    }

    private static ScriptPart part() {
        var part = new ScriptPart();
        part.setId(10L);
        part.setOrderIndex(1);
        part.setText("One two three. Four five six.");
        part.setAudioFile("part-01.wav");
        return part;
    }

    private static PartImage image(String file, String beatText) {
        var image = new PartImage();
        image.setFile(file);
        image.setBeatText(beatText);
        return image;
    }
}
