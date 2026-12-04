package com.curiosity.agent_backend.dto;

import com.curiosity.agent_backend.domain.PartImage;
import com.curiosity.agent_backend.domain.ScriptPart;

import java.util.List;

/** Bölüm: metin + ses + sırayla gösterilecek görseller. */
public record PartResponse(
        Long id,
        int orderIndex,
        String text,
        String audioFile,
        List<Image> images
) {
    // beatText/source/query/credit: hızlı kesim vuruşu (belgesel düzende boş; source null = AI)
    public record Image(Long id, int orderIndex, String prompt, boolean manualPrompt, String file,
                        String beatText, String source, String query, String credit,
                        boolean hasVideo, String videoModel, String motion) {
        public static Image from(PartImage image) {
            return new Image(image.getId(), image.getOrderIndex(), image.getPrompt(),
                    Boolean.TRUE.equals(image.getManualPrompt()), image.getFile(), image.getBeatText(),
                    image.getSource() == null ? "AI" : image.getSource(), image.getQuery(), image.getCredit(),
                    image.getVideoFile() != null, image.getVideoModel(), image.getMotion());
        }
    }

    public static PartResponse from(ScriptPart part, List<PartImage> images) {
        return new PartResponse(part.getId(), part.getOrderIndex(), part.getText(), part.getAudioFile(),
                images.stream().map(Image::from).toList());
    }
}
