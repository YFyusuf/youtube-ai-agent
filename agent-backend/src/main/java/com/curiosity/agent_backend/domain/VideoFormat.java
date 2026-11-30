package com.curiosity.agent_backend.domain;

/** Video biçimi: klasörü ve çıktı çözünürlüğünü belirler. */
public enum VideoFormat {
    LONG("long", 1920, 1080),
    SHORT("shorts", 1080, 1920);

    private final String folder;
    private final int width;
    private final int height;

    VideoFormat(String folder, int width, int height) {
        this.folder = folder;
        this.width = width;
        this.height = height;
    }

    public String folder() {
        return folder;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }
}
