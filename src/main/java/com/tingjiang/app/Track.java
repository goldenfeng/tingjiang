package com.tingjiang.app.player;

/** 一首音频：内容 URI（SAF 或远端 URL）+ 显示名 + 所在子目录 + 文件时间戳 + 同名歌词文件。 */
public class Track {

    /** 本地 SAF 目录树里的文件。 */
    public static final int SRC_LOCAL = 0;
    /** WebDAV（http/https）。 */
    public static final int SRC_WEBDAV = 1;
    /** Samba（smb://）。 */
    public static final int SRC_SMB = 2;

    public final String uri;
    public final String name;
    public final String folder;
    public final long lastModified;
    /** 同目录同名 .lrc 的 URI，可能为 null。 */
    public String lyricsUri;
    /** 来源类型：SRC_LOCAL / SRC_WEBDAV / SRC_SMB。 */
    public final int sourceType;
    /** 远端目录的 base（用于回查用户名/密码），本地为 null。 */
    public final String remoteBaseUrl;

    public Track(String uri, String name, String folder, long lastModified) {
        this(uri, name, folder, lastModified, null);
    }

    public Track(String uri, String name, String folder, long lastModified, String lyricsUri) {
        this(uri, name, folder, lastModified, lyricsUri, SRC_LOCAL, null);
    }

    public Track(String uri, String name, String folder, long lastModified, String lyricsUri,
                 int sourceType, String remoteBaseUrl) {
        this.uri = uri;
        this.name = name;
        this.folder = folder == null ? "" : folder;
        this.lastModified = lastModified;
        this.lyricsUri = lyricsUri;
        this.sourceType = sourceType;
        this.remoteBaseUrl = remoteBaseUrl;
    }

    @Override
    public String toString() {
        return name;
    }
}
