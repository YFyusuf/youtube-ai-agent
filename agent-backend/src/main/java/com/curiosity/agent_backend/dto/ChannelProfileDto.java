package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.Channel;

/**
 * Kanal profilinin düzenlenebilir alanları. Boş (null/"") alan agent'taki varsayılanı
 * (Curiosity of Things) kullanır; questionEnding null ise açık sayılır.
 */
public record ChannelProfileDto(String description, String tone, String review, String visualRules,
                                String visualStyle, String thumbnailStyle, Boolean questionEnding,
                                String editStyle) {
    public static ChannelProfileDto from(Channel channel) {
        return new ChannelProfileDto(channel.getDescription(), channel.getTone(), channel.getReview(),
                channel.getVisualRules(), channel.getVisualStyle(), channel.getThumbnailStyle(),
                channel.getQuestionEnding(), channel.getEditStyle());
    }
}
