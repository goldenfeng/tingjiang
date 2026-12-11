package com.tingjiang.app.player;

/** 一首音频：内容 URI（SAF）+ 显示名 + 所在子目录 + 文件时间戳 + 同名歌词文件。 */
public class Track {

    public final String uri;
    public final String name;
    public final String folder;
    public final long lastModified;
    /** 同目录同名 .lrc 的 content URI，可能为 null。 */
    public String lyricsUri;

    public Track(String uri, String name, String folder, long lastModified) {
        this(uri, name, folder, lastModified, null);
    }

    public Track(String uri, String name, String folder, long lastModified, String lyricsUri) {
        this.uri = uri;
        this.name = name;
        this.folder = folder == null ? "" : folder;
        this.lastModified = lastModified;
        this.lyricsUri = lyricsUri;
    }

    @Override
    public String toString() {
        return name;
    }
}
