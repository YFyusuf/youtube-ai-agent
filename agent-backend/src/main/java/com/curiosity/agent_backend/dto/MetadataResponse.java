package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.VideoMetadata;

import java.util.List;

public record MetadataResponse(String title, List<String> titleOptions, String description, List<String> tags) {
    public static MetadataResponse from(VideoMetadata metadata) {
        if (metadata == null || metadata.getTitle() == null) return null;
        return new MetadataResponse(metadata.getTitle(), metadata.titleOptionList(),
                metadata.getDescription(), metadata.tagList());
    }
}
