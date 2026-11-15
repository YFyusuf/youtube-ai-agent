package com.curiosity.agent_backend.service;

import com.curiosity.agent_backend.domain.*;
import com.curiosity.agent_backend.repository.VideoProjectRepository;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoProjectServiceTest {
    final VideoProjectRepository projects = mock(VideoProjectRepository.class);
    final VideoProjectService service = new VideoProjectService(projects);

    @Test void topicFallbackCreatesTwelveOrderedPendingSteps() {
        when(projects.save(any())).thenAnswer(call -> call.getArgument(0));
        var project = service.createProject("  Kayıp Şehir!! ", "");
        assertEquals("kayıp-şehir", project.getFolderName());
        var expected = java.util.List.of("SCRIPT_GENERATE", "SCRIPT_REVIEW", "SCRIPT_SPLIT",
                "TTS_GENERATE", "TTS_QC", "IMAGE_PROMPT", "IMAGE_GENERATE", "IMAGE_QC",
                "EDIT", "THUMBNAIL", "METADATA", "UPLOAD");
        assertEquals(expected, project.getSteps().stream().map(s -> s.getType().name()).toList());
        for (int i = 0; i < 12; i++) {
            var step = project.getSteps().get(i);
            assertEquals(i, step.getOrderIndex());
            assertSame(project, step.getProject());
            assertEquals(StepStatus.PENDING, step.getStatus());
        }
    }

    @Test void rejectsEmptySanitizedFolder() {
        assertThrows(IllegalArgumentException.class, () -> service.createProject("topic", "../"));
        verify(projects, never()).save(any());
    }
}
