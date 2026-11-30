package com.curiosity.agent_backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record UpdateMetadataRequest(
        @NotBlank(message = "Başlık boş olamaz") String title,
        @NotNull(message = "Açıklama gerekli") String description,
        List<String> tags
) {
}
