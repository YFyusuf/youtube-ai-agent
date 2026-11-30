package com.curiosity.agent_backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.Arrays;
import java.util.List;

/** YouTube'a gidecek başlık/açıklama/etiketler. Listeler tek kolonda tutulur (ayraçla). */
@Embeddable
@Getter
@NoArgsConstructor
public class VideoMetadata {
    public static final int TITLE_MAX = 100;
    public static final int DESCRIPTION_MAX = 5000;
    public static final int TAGS_TOTAL_MAX = 500;

    @Column(name = "meta_title", length = 200)
    private String title;

    // Modelin önerdiği 3 başlık, satır satır
    @Column(name = "meta_title_options", columnDefinition = "TEXT")
    private String titleOptions;

    @Column(name = "meta_description", columnDefinition = "TEXT")
    private String description;

    // Virgülle ayrılmış (YouTube'un 500 karakter sınırı da bu biçimde sayılır)
    @Column(name = "meta_tags", columnDefinition = "TEXT")
    private String tags;

    public VideoMetadata(String title, List<String> titleOptions, String description, List<String> tags) {
        this.title = title;
        this.titleOptions = String.join("\n", titleOptions);
        this.description = description;
        this.tags = String.join(",", tags);
    }

    public List<String> titleOptionList() {
        return split(titleOptions, "\n");
    }

    public List<String> tagList() {
        return split(tags, ",");
    }

    private static List<String> split(String value, String separator) {
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(separator)).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
