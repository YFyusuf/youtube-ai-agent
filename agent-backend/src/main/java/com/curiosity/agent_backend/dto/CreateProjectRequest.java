package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.VideoFormat;
import jakarta.validation.constraints.NotBlank;

public record CreateProjectRequest(
        @NotBlank(message = "topic boş olamaz") String topic,
        String folderName, // boş bırakılırsa topic'ten türetilir
        Long channelId,    // boşsa varsayılan kanal
        VideoFormat format, // boşsa LONG
        Long seriesId      // doluysa dizinin bir sonraki bölümü olarak açılır (kanal dizinin kanalı)
) {
}
