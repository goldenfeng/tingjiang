package com.tingjiang.app.player;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.Charset;

/**
 * 从音频文件流式读取内嵌标签：封面图（ID3 APIC / FLAC PICTURE / MP4 covr /
 * Vorbis METADATA_BLOCK_PICTURE）与歌词（ID3 USLT / Vorbis LYRICS / MP4 ©lyr）。
 * 纯 Java 解析，不引入第三方库，只读用户已授权的 SAF 目录。
 */
public final class Tags {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset LATIN1 = Charset.forName("ISO-8859-1");
    private static final int MAX_BOX = 64 * 1024 * 1024;

    public byte[] picture;
    public String lyrics;

    private Tags() {
    }

    public static Tags read(Context ctx, String uriString) {
        final Tags t = new Tags();
        if (uriString == null) {
            return t;
        }
        InputStream raw = null;
        try {
            raw = ctx.getContentResolver().openInputStream(Uri.parse(uriString));
            if (raw == null) {
                return t;
            }
            final PushbackInputStream pin = new PushbackInputStream(
                    new BufferedInputStream(raw, 65536), 64);
            final byte[] magic = new byte[12];
            final int n = readFully(pin, magic);
            if (n < 4) {
                return t;
            }
            pin.unread(magic, 0, n);
            if (magic[0] == 'I' && magic[1] == 'D' && magic[2] == '3') {
                parseId3(new In(pin), t);
            } else if (magic[0] == 'f' && magic[1] == 'L' && magic[2] == 'a' && magic[3] == 'C') {
                parseFlac(new In(pin), t);
            } else if (magic[0] == 'O' && magic[1] == 'g' && magic[2] == 'g' && magic[3] == 'S') {
                parseOgg(new In(pin), t);
            } else {
                parseMp4(new In(pin), t);
            }
        } catch (Throwable ignored) {
        } finally {
            close(raw);
        }
        return t;
    }

    // ---------------------------------------------------------------- 工具

    private static void close(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int readFully(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            final int r = in.read(b, off, b.length - off);
            if (r < 0) {
                break;
            }
            off += r;
        }
        return off;
    }

    private static byte[] copy(byte[] src, int from, int to) {
        if (from < 0) from = 0;
        if (to > src.length) to = src.length;
        if (from >= to) return null;
        final byte[] r = new byte[to - from];
        System.arraycopy(src, from, r, 0, to - from);
        return r;
    }

    /** 找到图像数据的起点（防止描述字段解析偏差），找不到就原样返回。 */
    private static byte[] imageTail(byte[] d) {
        if (d == null || d.length < 8) {
            return d;
        }
        final int max = d.length;
        for (int i = 0; i < max - 4; i++) {
            if (i + 2 < max && (d[i] & 0xFF) == 0xFF && d[i + 1] == (byte) 0xD8
                    && d[i + 2] == (byte) 0xFF) {
                return copy(d, i, max);
            }
            if (i + 8 < max && (d[i] & 0xFF) == 0x89 && d[i + 1] == 'P' && d[i + 2] == 'N'
                    && d[i + 3] == 'G') {
                return copy(d, i, max);
            }
            if (i + 6 < max && d[i] == 'G' && d[i + 1] == 'I' && d[i + 2] == 'F'
                    && d[i + 3] == '8') {
                return copy(d, i, max);
            }
            if (i + 12 < max && d[i] == 'R' && d[i + 1] == 'I' && d[i + 2] == 'F'
                    && d[i + 3] == 'F' && d[i + 8] == 'W' && d[i + 9] == 'E'
                    && d[i + 10] == 'B' && d[i + 11] == 'P') {
                return copy(d, i, max);
            }
            if (i + 12 < max && d[i] == 'f' && d[i + 1] == 't' && d[i + 2] == 'y'
                    && d[i + 3] == 'p' && d[i + 8] == 'a' && d[i + 9] == 'v'
                    && d[i + 10] == 'i' && d[i + 11] == 'f') {
                return copy(d, i, max);
            }
            if (i + 2 < max && d[i] == 'B' && d[i + 1] == 'M'
                    && i + 6 < max && (d[i + 6] & 0xFF) == 0) {
                return copy(d, i, max);
            }
        }
        return d;
    }

    private static String text(byte[] d, int enc) {
        if (d == null) {
            return null;
        }
        try {
            switch (enc) {
                case 1:
                case 2:
                    if (d.length > 2 && (d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF) {
                        return new String(copy(d, 2, d.length), "UTF-16BE");
                    }
                    if (d.length > 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) {
                        return new String(copy(d, 2, d.length), "UTF-16LE");
                    }
                    return new String(d, "UTF-16BE");
                case 3:
                    return new String(d, UTF8);
                default:
                    return new String(d, LATIN1);
            }
        } catch (Throwable t) {
            return new String(d, LATIN1);
        }
    }

    private static int syncsafe(byte[] b, int off) {
        int v = 0;
        for (int i = off; i < off + 4; i++) {
            v = (v << 7) | (b[i] & 0x7F);
        }
        return v;
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static int le32(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
    }

    // ---------------------------------------------------------------- ID3v2

    private static void parseId3(In in, Tags t) {
        try {
            final byte[] h = in.bytes(10);
            final int ver = h[3] & 0xFF;
            final int flags = h[5] & 0xFF;
            final int size = ver == 4 ? syncsafe(h, 6) : be32(h, 6);
            if (size <= 0 || size > 8 * 1024 * 1024 || ver < 2) {
                return;
            }
            final int end = 10 + size;
            int pos = 10;
            if ((flags & 0x40) != 0) {
                final byte[] e = in.bytes(4);
                final int esz = ver == 4 ? syncsafe(e, 0) : be32(e, 0);
                if (esz > 0) {
                    in.skip(esz);
                    pos += 4 + esz;
                } else {
                    pos += 4;
                }
            }
            while (pos + 10 <= end) {
                final int fhLen = ver == 2 ? 6 : 10;
                final byte[] fh = in.bytes(fhLen);
                pos += fhLen;
                if (fh[0] == 0) {
                    break;
                }
                final String id = new String(fh, 0, ver == 2 ? 3 : 4, LATIN1);
                final int fsz;
                if (ver == 2) {
                    fsz = ((fh[3] & 0xFF) << 16) | ((fh[4] & 0xFF) << 8) | (fh[5] & 0xFF);
                } else if (ver == 4) {
                    fsz = syncsafe(fh, 4);
                } else {
                    fsz = be32(fh, 4);
                }
                if (fsz <= 0 || pos + fsz > end) {
                    break;
                }
                final byte[] data = in.bytes(fsz);
                pos += fsz;
                if (("APIC".equals(id) || "PIC".equals(id)) && t.picture == null) {
                    t.picture = id3Picture(data, "PIC".equals(id));
                } else if ("USLT".equals(id) && t.lyrics == null) {
                    t.lyrics = id3Lyrics(data);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] id3Picture(byte[] d, boolean v22) {
        if (d == null || d.length < 4) {
            return null;
        }
        try {
            final int enc = d[0] & 0xFF;
            final int step = (enc == 1 || enc == 2) ? 2 : 1;
            int p = 1;
            if (v22) {
                // v2.2：3 字节图片格式（如 "JPG"），随后是类型 1 字节
                p = 4;
            } else {
                // MIME 以 0 结尾
                while (p < d.length && d[p] != 0) {
                    p++;
                }
                p++; // 跳过 MIME 的 0
                p++; // 图片类型
            }
            // 描述串（按编码宽度找终止符）
            final int start = p;
            while (p + step - 1 < d.length) {
                if (d[p] == 0 && (step == 1 || d[p + 1] == 0)) {
                    p += step;
                    break;
                }
                p += step;
            }
            if (p >= d.length) {
                p = start;
            }
            return imageTail(copy(d, p, d.length));
        } catch (Throwable t) {
            return imageTail(d);
        }
    }

    /** USLT: enc + lang(3) + 描述 + 正文 */
    private static String id3Lyrics(byte[] d) {
        if (d == null || d.length < 5) {
            return null;
        }
        final int enc = d[0] & 0xFF;
        final int step = (enc == 1 || enc == 2) ? 2 : 1;
        int p = 4;
        while (p + step - 1 < d.length) {
            if (d[p] == 0 && (step == 1 || d[p + 1] == 0)) {
                p += step;
                break;
            }
            p += step;
        }
        if (p >= d.length) {
            return "";
        }
        return text(copy(d, p, d.length), enc);
    }

    // ---------------------------------------------------------------- FLAC

    private static void parseFlac(In in, Tags t) {
        try {
            in.skip(4);
            int guard = 0;
            while (guard++ < 64) {
                final int head = in.u8();
                final boolean last = (head & 0x80) != 0;
                final int type = head & 0x7F;
                final int len = in.be24();
                if (type == 6) {
                    if (t.picture == null) {
                        t.picture = flacPicture(in.bytes(len));
                    } else {
                        in.skip(len);
                    }
                } else if (type == 4) {
                    comment(in.bytes(len), 0, t);
                } else {
                    in.skip(len);
                }
                if (last || type == 127) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] flacPicture(byte[] d) {
        if (d == null || d.length < 8) {
            return null;
        }
        try {
            int p = 4;
            final int mimeLen = be32(d, p);
            p += 4 + mimeLen;
            final int descLen = be32(d, p);
            p += 4 + descLen;
            p += 16; // 宽 高 位深 索引色
            final int dataLen = be32(d, p);
            p += 4;
            if (dataLen <= 0 || p + dataLen > d.length) {
                return null;
            }
            return imageTail(copy(d, p, p + dataLen));
        } catch (Throwable t) {
            return null;
        }
    }

    /** Vorbis 注释块：厂商长度 + 厂商 + 条目数 + 每条 (长度+KEY=VALUE)。off 为注释起点。 */
    private static void comment(byte[] d, int off, Tags t) {
        try {
            int p = off;
            final int vendorLen = le32(d, p);
            p += 4 + vendorLen;
            final int count = le32(d, p);
            p += 4;
            for (int i = 0; i < count; i++) {
                if (p + 4 > d.length) {
                    break;
                }
                final int len = le32(d, p);
                p += 4;
                if (len <= 0 || p + len > d.length) {
                    break;
                }
                // Vorbis 注释规范要求 UTF-8
                final String kv = text(copy(d, p, p + len), 3);
                p += len;
                final int eq = kv.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                final String key = kv.substring(0, eq);
                final String val = kv.substring(eq + 1);
                if (t.picture == null
                        && ("METADATA_BLOCK_PICTURE".equals(key) || "COVERART".equals(key))) {
                    t.picture = base64Picture(val);
                } else if (t.lyrics == null
                        && ("LYRICS".equals(key) || "UNSYNCEDLYRICS".equals(key))) {
                    t.lyrics = val;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] base64Picture(String b64) {
        if (b64 == null || b64.isEmpty()) {
            return null;
        }
        try {
            final byte[] raw = Base64.decode(b64.trim(), Base64.DEFAULT);
            if (raw == null || raw.length == 0) {
                return null;
            }
            final byte[] pic = flacPicture(raw);
            return pic != null ? pic : imageTail(raw);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- OGG / Opus

    private static void parseOgg(In in, Tags t) {
        try {
            for (int page = 0; page < 8; page++) {
                final byte[] h = in.bytes(27);
                if (!(h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S')) {
                    return;
                }
                final int nsegs = h[26] & 0xFF;
                final byte[] segs = in.bytes(nsegs);
                int len = 0;
                for (int i = 0; i < segs.length; i++) {
                    len += segs[i] & 0xFF;
                }
                final byte[] data = in.bytes(len);
                int off = -1;
                if (data.length > 7 && (data[0] & 0xFF) == 3 && data[1] == 'v' && data[2] == 'o'
                        && data[3] == 'r' && data[4] == 'b' && data[5] == 'i'
                        && data[6] == 's') {
                    off = 7;
                } else if (data.length > 8 && data[0] == 'O' && data[1] == 'p' && data[2] == 'u'
                        && data[3] == 's' && data[4] == 'T' && data[5] == 'a'
                        && data[6] == 'g' && data[7] == 's') {
                    off = 8;
                }
                if (off > 0) {
                    comment(data, off, t);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- MP4 / M4A

    private static void parseMp4(In in, Tags t) {
        parseBoxes(in, Long.MAX_VALUE, t, 0);
    }

    private static void parseBoxes(In in, long end, Tags t, int depth) {
        if (depth > 8) {
            return;
        }
        try {
            while (in.pos + 8 <= end) {
                final long size = in.be32u();
                final String type = new String(in.bytes(4), LATIN1);
                long payload;
                if (size == 0) {
                    return; // 延伸到文件尾，通常是最后一个 box
                } else if (size == 1) {
                    payload = in.be64u() - 16;
                } else {
                    payload = size - 8;
                }
                if (payload < 0 || payload > MAX_BOX) {
                    return;
                }
                final long boxEnd = Math.min(in.pos + payload, end);
                if ("moov".equals(type) || "trak".equals(type) || "mdia".equals(type)
                        || "minf".equals(type) || "stbl".equals(type)
                        || "udta".equals(type) || "ilst".equals(type)) {
                    parseBoxes(in, boxEnd, t, depth + 1);
                } else if ("meta".equals(type)) {
                    in.skip(4);
                    parseBoxes(in, boxEnd, t, depth + 1);
                } else if ("covr".equals(type)) {
                    if (t.picture == null) {
                        t.picture = mp4Payload(in, boxEnd, true);
                    }
                } else if ("\u00A9lyr".equals(type)) {
                    if (t.lyrics == null) {
                        final byte[] s = mp4Payload(in, boxEnd, false);
                        if (s != null) {
                            t.lyrics = text(s, 3);
                        }
                    }
                }
                if (in.pos < boxEnd) {
                    in.skip(boxEnd - in.pos);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读 ilst 项里的 data box（前 8 字节为类型标识 + locale）。image=true 返回图像，否则返回文本字节。 */
    private static byte[] mp4Payload(In in, long end, boolean image) {
        try {
            while (in.pos + 8 <= end) {
                final long size = in.be32u();
                final String type = new String(in.bytes(4), LATIN1);
                if (size < 16 || size > MAX_BOX) {
                    return null;
                }
                final long payload = size - 8;
                final long dataEnd = in.pos + payload;
                if ("data".equals(type)) {
                    in.skip(8);
                    final int len = (int) Math.min(Integer.MAX_VALUE, dataEnd - in.pos);
                    final byte[] d = in.bytes(len);
                    return image ? imageTail(d) : d;
                }
                if (in.pos < dataEnd) {
                    in.skip(dataEnd - in.pos);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------- 流包装

    private static final class In {
        private final InputStream s;
        long pos;

        In(InputStream s) {
            this.s = s;
        }

        int u8() throws IOException {
            final int v = s.read();
            if (v < 0) {
                throw new EOFException();
            }
            pos++;
            return v;
        }

        int be24() throws IOException {
            return (u8() << 16) | (u8() << 8) | u8();
        }

        long be32u() throws IOException {
            long v = 0;
            for (int i = 0; i < 4; i++) {
                v = (v << 8) | u8();
            }
            return v;
        }

        long be64u() throws IOException {
            long v = 0;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | u8();
            }
            return v;
        }

        byte[] bytes(int n) throws IOException {
            if (n < 0) {
                throw new IOException("negative length");
            }
            final byte[] b = new byte[n];
            int off = 0;
            while (off < n) {
                final int r = s.read(b, off, n - off);
                if (r < 0) {
                    throw new EOFException();
                }
                off += r;
            }
            pos += n;
            return b;
        }

        void skip(long n) throws IOException {
            while (n > 0) {
                final long r = s.skip(n);
                if (r <= 0) {
                    if (s.read() < 0) {
                        throw new EOFException();
                    }
                    pos += 1;
                    n -= 1;
                } else {
                    pos += r;
                    n -= r;
                }
            }
        }
    }
}
