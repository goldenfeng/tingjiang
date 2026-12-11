package com.tingjiang.app.player;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 歌词：优先读同目录同名 .lrc，其次读文件内嵌歌词（ID3 USLT / Vorbis LYRICS）。
 * 带 [mm:ss.xx] 时间戳的按时间滚动高亮，纯文本按静态显示。
 */
public final class Lyrics {

    public static final class Line {
        public final int timeMs;
        public final String text;

        Line(int timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    public final List<Line> lines;
    public final boolean timed;
    public final String source; // "lrc" / "tag" / ""

    private Lyrics(List<Line> lines, boolean timed, String source) {
        this.lines = lines;
        this.timed = timed;
        this.source = source;
    }

    public static Lyrics empty() {
        return new Lyrics(new ArrayList<Line>(), false, "");
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    /** 取当前时间对应的行号；非时间轴歌词返回 -1。 */
    public int indexAt(int posMs) {
        if (!timed || lines.isEmpty()) {
            return -1;
        }
        int lo = 0;
        int hi = lines.size() - 1;
        int best = -1;
        while (lo <= hi) {
            final int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= posMs) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    public static Lyrics load(Context ctx, Track track) {
        if (track == null) {
            return empty();
        }
        if (track.lyricsUri != null && !track.lyricsUri.isEmpty()) {
            final String raw = readText(ctx, track.lyricsUri);
            if (raw != null && raw.trim().length() > 0) {
                final Lyrics l = parse(raw, "lrc");
                if (!l.isEmpty()) {
                    return l;
                }
            }
        }
        try {
            final Tags tags = Tags.read(ctx, track.uri);
            if (tags.lyrics != null && tags.lyrics.trim().length() > 0) {
                final Lyrics l = parse(tags.lyrics, "tag");
                if (!l.isEmpty()) {
                    return l;
                }
            }
        } catch (Throwable ignored) {
        }
        return empty();
    }

    public static Lyrics parse(String raw, String source) {
        final List<Line> out = new ArrayList<Line>();
        if (raw == null) {
            return new Lyrics(out, false, source);
        }
        boolean anyTime = false;
        int offset = 0;
        final String[] rows = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String row : rows) {
            String line = row.trim();
            if (line.isEmpty()) {
                continue;
            }
            int p = 0;
            final List<Integer> stamps = new ArrayList<Integer>();
            while (p < line.length() && line.charAt(p) == '[') {
                final int close = line.indexOf(']', p);
                if (close < 0) {
                    break;
                }
                final String tag = line.substring(p + 1, close).trim();
                final int t = parseStamp(tag);
                if (t >= 0) {
                    stamps.add(t);
                    p = close + 1;
                } else if (tag.toLowerCase(java.util.Locale.US).startsWith("offset:")) {
                    offset = parseInt(tag.substring(7).trim(), 0);
                    p = close + 1;
                } else if (tag.indexOf(':') > 0) {
                    p = close + 1; // 元信息 [ar:][ti:][al:] 等
                } else {
                    break;
                }
            }
            final String body = line.substring(p).trim();
            if (stamps.isEmpty()) {
                if (!body.isEmpty()) {
                    out.add(new Line(-1, body));
                }
                continue;
            }
            anyTime = true;
            for (Integer s : stamps) {
                out.add(new Line(Math.max(0, s + offset), body));
            }
        }
        // 时间轴歌词按时间排序；纯文本保持原顺序
        if (anyTime) {
            final List<Line> timedOnly = new ArrayList<Line>();
            for (Line l : out) {
                if (l.timeMs >= 0) {
                    timedOnly.add(l);
                }
            }
            Collections.sort(timedOnly, new Comparator<Line>() {
                @Override
                public int compare(Line a, Line b) {
                    return Integer.compare(a.timeMs, b.timeMs);
                }
            });
            return new Lyrics(timedOnly, true, source);
        }
        return new Lyrics(out, false, source);
    }

    /** [mm:ss.xx] / [mm:ss:xx] / [mm:ss] / [hh:mm:ss.xx] → 毫秒，失败返回 -1。 */
    private static int parseStamp(String tag) {
        if (tag == null || tag.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < tag.length(); i++) {
            final char c = tag.charAt(i);
            if (!(Character.isDigit(c) || c == ':' || c == '.')) {
                return -1;
            }
        }
        final int first = tag.indexOf(':');
        if (first < 0) {
            return -1;
        }
        try {
            int hours = 0;
            int minutes;
            String rest;
            final int second = tag.indexOf(':', first + 1);
            final int dot = tag.indexOf('.', first + 1);
            final int split = second > 0 ? second : dot;
            if (second > 0) {
                // [hh:mm:ss] 或 [hh:mm:ss.xx]
                hours = Integer.parseInt(tag.substring(0, first));
                minutes = Integer.parseInt(tag.substring(first + 1, second));
                rest = tag.substring(second + 1);
            } else {
                minutes = Integer.parseInt(tag.substring(0, first));
                rest = tag.substring(first + 1);
            }
            int seconds;
            int millis = 0;
            final int d = rest.indexOf('.');
            if (d >= 0) {
                seconds = Integer.parseInt(rest.substring(0, d));
                String frac = rest.substring(d + 1);
                if (frac.length() > 3) {
                    frac = frac.substring(0, 3);
                }
                millis = parseInt(frac, 0);
                if (frac.length() == 1) {
                    millis *= 100;
                } else if (frac.length() == 2) {
                    millis *= 10;
                }
            } else {
                seconds = Integer.parseInt(rest);
            }
            return ((hours * 60 + minutes) * 60 + seconds) * 1000 + millis;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 读取文本文件：先按 UTF-8 严格解码，失败退回 GB18030（老 LRC 常见）。 */
    static String readText(Context ctx, String uriString) {
        InputStream in = null;
        try {
            in = ctx.getContentResolver().openInputStream(Uri.parse(uriString));
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 2 * 1024 * 1024) {
                    break;
                }
                bos.write(buf, 0, n);
            }
            byte[] b = bos.toByteArray();
            if (b.length == 0) {
                return "";
            }
            int off = 0;
            if (b.length > 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
                off = 3;
            }
            return decodeStrict(b, off, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String decodeStrict(byte[] b, int off, String cs) {
        try {
            CharsetDecoder dec = Charset.forName(cs).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(b, off, b.length - off)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, off, b.length - off, Charset.forName("GB18030"));
        } catch (Throwable t) {
            return new String(b, off, b.length - off);
        }
    }
}
