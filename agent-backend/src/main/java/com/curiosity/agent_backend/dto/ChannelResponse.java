package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.Channel;

// voiceEngine (QWEN | XTTS) ve contentType (DOCUMENTARY | SERIES): seçilmediyse varsayılan
public record ChannelResponse(Long id, String slug, String name, String voiceFile, String voiceEngine,
                              String contentType, ChannelProfileDto profile) {
    public static ChannelResponse from(Channel channel) {
        return new ChannelResponse(channel.getId(), channel.getSlug(), channel.getName(), channel.getVoiceFile(),
                channel.effectiveVoiceEngine().name(), channel.effectiveContentType().name(),
                ChannelProfileDto.from(channel));
    }
}
