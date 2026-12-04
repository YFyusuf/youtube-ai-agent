package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.Series;
import com.curiosity.agent_backend.domain.SeriesCharacter;

import java.util.List;

public record SeriesResponse(Long id, Long channelId, String channelName, String name, String premise,
                             Integer dialogueShare, long episodeCount, List<Character> characters) {

    public record Character(Long id, String name, String tag, String appearance, String personality,
                            String voiceDescription, boolean hasImage, boolean hasVoice) {
        public static Character from(SeriesCharacter c) {
            return new Character(c.getId(), c.getName(), c.getTag(), c.getAppearance(), c.getPersonality(),
                    c.getVoiceDescription(), c.getImageFile() != null, c.getVoiceFile() != null);
        }
    }

    public static SeriesResponse from(Series series, long episodeCount, List<SeriesCharacter> characters) {
        return new SeriesResponse(series.getId(), series.getChannel().getId(), series.getChannel().getName(),
                series.getName(), series.getPremise(), series.getDialogueShare(), episodeCount,
                characters.stream().map(Character::from).toList());
    }
}
