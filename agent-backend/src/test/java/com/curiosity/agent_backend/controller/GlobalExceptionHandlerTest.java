package com.curiosity.agent_backend.controller;

import com.curiosity.agent_backend.service.PipelineInputException;
import com.curiosity.agent_backend.service.VideoProjectService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GlobalExceptionHandlerTest {
    @Test void projectEndpointExposesOnlyBusinessValidationMessages() throws Exception {
        var projects = mock(VideoProjectService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new VideoProjectController(projects, null, null, null, null, null, null, null, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(projects.getProject(99L))
                .thenThrow(new PipelineInputException("Proje bulunamadı."))
                .thenThrow(new IllegalArgumentException("PRIVATE-SENTINEL"));
        mvc.perform(get("/api/projects/99"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Proje bulunamadı."));
        mvc.perform(get("/api/projects/99"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").exists())
                .andExpect(content().string(not(containsString("PRIVATE-SENTINEL"))));
        mvc.perform(get("/api/projects/not-a-number")).andExpect(status().isBadRequest());
    }
}
