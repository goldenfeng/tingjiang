package com.tingjiang.app.player;

import android.media.MediaDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * 让 MediaPlayer 能直接播放需要 Basic 认证的 WebDAV 文件。
 * 用 HTTP Range 做随机读，并缓存最近一段数据，避免每个小块都发一次请求。
 * 构造时会做一次网络请求（取文件大小），必须在后台线程创建。
 */
public class WebDavMediaDataSource extends MediaDataSource {

    private static final int CHUNK = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 20000;

    private final String url;
    private final String authHeader;
    private final long size;

    private byte[] cache = new byte[0];
    private long cacheStart = -1;
    private volatile boolean closed;

    public WebDavMediaDataSource(String url, String user, String pass) throws Exception {
        this.url = url;
        String u = user == null ? "" : user.trim();
        this.authHeader = u.isEmpty() ? null
                : "Basic " + android.util.Base64.encodeToString(
                        (u + ":" + (pass == null ? "" : pass)).getBytes("UTF-8"),
                        android.util.Base64.NO_WRAP);
        this.size = resolveSize();
        if (this.size <= 0) {
            throw new IOException("无法获取文件大小");
        }
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int length) throws IOException {
        if (closed || position < 0 || length <= 0) {
            return -1;
        }
        if (position >= size) {
            return -1;
        }
        int want = (int) Math.min(length, size - position);
        if (cacheStart >= 0 && position >= cacheStart && position + want <= cacheStart + cache.length) {
            System.arraycopy(cache, (int) (position - cacheStart), buffer, offset, want);
            return want;
        }
        int got = fill(position, want);
        if (got <= 0) {
            return -1;
        }
        int n = Math.min(want, got);
        System.arraycopy(cache, 0, buffer, offset, n);
        return n;
    }

    /** 从 position 起读一段（最多 CHUNK 字节）进缓存，返回实际读到的长度。 */
    private int fill(long position, int want) throws IOException {
        int len = (int) Math.min(CHUNK, size - position);
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Range",
                    String.format(Locale.US, "bytes=%d-%d", position, position + len - 1));
            if (authHeader != null) {
                conn.setRequestProperty("Authorization", authHeader);
            }
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            in = conn.getInputStream();
            if (code == HttpURLConnection.HTTP_OK && position > 0) {
                // 服务器忽略了 Range：只能把前面的字节读掉
                long skip = position;
                while (skip > 0) {
                    long s = in.skip(skip);
                    if (s <= 0) {
                        if (in.read() < 0) {
                            return 0;
                        }
                        s = 1;
                    }
                    skip -= s;
                }
            }
            byte[] buf = new byte[len];
            int total = 0;
            while (total < len) {
                int r = in.read(buf, total, len - total);
                if (r <= 0) {
                    break;
                }
                total += r;
            }
            if (total <= 0) {
                return 0;
            }
            cache = total == len ? buf : java.util.Arrays.copyOf(buf, total);
            cacheStart = position;
            return total;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 用 Range: bytes=0-0 探测总长度（兼容不返回 Content-Length 的服务器）。 */
    private long resolveSize() throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Range", "bytes=0-0");
            if (authHeader != null) {
                conn.setRequestProperty("Authorization", authHeader);
            }
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash > 0) {
                    try {
                        return Long.parseLong(cr.substring(slash + 1).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            long cl = conn.getContentLengthLong();
            if (cl > 0) {
                return cl;
            }
            return -1;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    @Override
    public long getSize() {
        return size;
    }

    @Override
    public void close() {
        closed = true;
        cache = new byte[0];
        cacheStart = -1;
    }
}
