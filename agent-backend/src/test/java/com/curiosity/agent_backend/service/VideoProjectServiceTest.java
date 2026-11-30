package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.ChannelRepository;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoProjectServiceTest {
    final VideoProjectRepository projects = mock(VideoProjectRepository.class);
    final ChannelRepository channels = mock(ChannelRepository.class);
    final VideoProjectService service = new VideoProjectService(projects, channels, "curiosity-of-things");

    private Channel channel(String slug) {
        var channel = new Channel();
        channel.setSlug(slug);
        channel.setName(slug);
        channel.setVoiceFile("narrator.wav");
        return channel;
    }

    @Test void topicFallbackCreatesOrderedPendingStepsInDefaultChannel() {
        when(projects.save(any())).thenAnswer(call -> call.getArgument(0));
        var main = channel("curiosity-of-things");
        when(channels.findBySlug("curiosity-of-things")).thenReturn(Optional.of(main));
        var project = service.createProject("  Kayıp Şehir!! ", "", null, null);
        assertEquals("kayip-sehir", project.getFolderName());
        assertSame(main, project.getChannel());
        assertEquals(VideoFormat.LONG, project.getFormat());
        var expected = java.util.List.of("SCRIPT", "SPLIT", "VISUAL_PROMPTS", "VOICE", "IMAGES",
                "RENDER", "METADATA", "THUMBNAIL", "PUBLISH", "ARCHIVE");
        assertEquals(expected, project.getSteps().stream().map(s -> s.getType().name()).toList());
        for (int i = 0; i < expected.size(); i++) {
            var step = project.getSteps().get(i);
            assertEquals(i, step.getOrderIndex());
            assertSame(project, step.getProject());
            assertEquals(StepStatus.PENDING, step.getStatus());
        }
    }

    @Test void explicitChannelAndFormatAreUsed() {
        when(projects.save(any())).thenAnswer(call -> call.getArgument(0));
        var other = channel("second-brand");
        when(channels.findById(7L)).thenReturn(Optional.of(other));
        var project = service.createProject("Topic", "x", 7L, VideoFormat.SHORT);
        assertSame(other, project.getChannel());
        assertEquals(VideoFormat.SHORT, project.getFormat());
    }

    @Test void unknownChannelIsRejected() {
        when(channels.findById(99L)).thenReturn(Optional.empty());
        assertThrows(PipelineInputException.class, () -> service.createProject("t", "x", 99L, null));
        verify(projects, never()).save(any());
    }

    @Test void rejectsEmptySanitizedFolder() {
        when(channels.findBySlug(any())).thenReturn(Optional.of(channel("curiosity-of-things")));
        assertThrows(IllegalArgumentException.class, () -> service.createProject("topic", "../", null, null));
        verify(projects, never()).save(any());
    }

    @Test void slugsAreAsciiAndBounded() {
        assertEquals("dyatlov-gecidi", Slugs.of("Dyatlov Geçidi"));
        assertEquals("istanbul-ogun-cig", Slugs.of("İSTANBUL Öğün Çığ"));
        assertEquals(Slugs.MAX_LENGTH, Slugs.of("a".repeat(80)).length());
        assertFalse(Slugs.of("ab-".repeat(30)).endsWith("-"));
        assertTrue(Slugs.isValid("mk-ultra"));
        assertFalse(Slugs.isValid("kayıp-şehir"));
        assertThrows(PipelineInputException.class, () -> Slugs.of("con"));
    }

    @Test void outputPathsFollowWorkspaceLayout() {
        var paths = new OutputPaths("C:\\CuriosityStudio\\", "G:/Drive/archive", projects);
        var project = new VideoProject();
        project.setId(1L);
        project.setFolderName("mk-ultra");
        project.setChannel(channel("curiosity-of-things"));
        project.setFormat(VideoFormat.SHORT);
        project.setCreatedAt(Instant.parse("2026-11-27T12:00:00Z"));
        String date = project.getCreatedAt().atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
        assertEquals("C:/CuriosityStudio/projects/curiosity-of-things/shorts/" + date + "_mk-ultra/audio",
                paths.directory(project, OutputPaths.AUDIO));
        assertEquals("C:/CuriosityStudio/assets/voices/narrator.wav", paths.voiceFile(project.getChannel()));
        project.setFolderName("kayıp");
        assertThrows(PipelineInputException.class, () -> paths.directory(project, OutputPaths.AUDIO));
    }
}
