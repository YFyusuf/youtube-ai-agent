package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.Channel;

public record ChannelResponse(Long id, String slug, String name, String voiceFile, ChannelProfileDto profile) {
    public static ChannelResponse from(Channel channel) {
        return new ChannelResponse(channel.getId(), channel.getSlug(), channel.getName(), channel.getVoiceFile(),
                ChannelProfileDto.from(channel));
    }
}
