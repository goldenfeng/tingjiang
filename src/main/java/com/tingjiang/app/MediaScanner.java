package com.tingjiang.app.player;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/**
 * 递归扫描用户选定的目录（SAF 目录树），把所有音频文件整理成播放列表。
 * 不申请任何存储权限，只依赖用户授权的那一个目录。
 */
public final class MediaScanner {

    public interface Callback {
        void onDone(List<Track> tracks);
    }

    private static final Set<String> EXT = new HashSet<String>();

    static {
        Collections.addAll(EXT, "mp3", "m4a", "m4b", "aac", "wav", "flac", "ogg", "oga",
                "opus", "wma", "amr", "aiff", "aif", "ape", "mp2", "mpga", "mid", "midi",
                "mka", "3gp", "ts", "caf", "ac3", "dts");
    }

    private MediaScanner() {
    }

    /** 扫描指定目录。recursive=false 时只看目录本身一层，不进入子文件夹。 */
    public static void scanAsync(final Context ctx, final Uri treeUri, final boolean recursive,
                                final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<Track> r;
                try {
                    r = scan(ctx, treeUri, recursive);
                } catch (Throwable t) {
                    r = new ArrayList<Track>();
                }
                final List<Track> result = r;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onDone(result);
                    }
                });
            }
        }, "media-scan").start();
    }

    public static List<Track> scan(Context ctx, Uri treeUri) {
        return scan(ctx, treeUri, true);
    }

    public static List<Track> scan(Context ctx, Uri treeUri, boolean recursive) {
        List<Track> out = new ArrayList<Track>();
        Map<String, String> lrc = new HashMap<String, String>();
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        walk(ctx, treeUri, rootId, "", 0, out, lrc, recursive);
        // 第二遍挂上同目录同名 .lrc（扫描顺序不可控，必须等全部扫完再匹配）
        for (Track t : out) {
            t.lyricsUri = lrc.get(lrcKey(t.folder, t.name));
        }
        sort(out, Store.SORT_NAME_ASC);
        return out;
    }

    /** 按用户选择的方式整理播放列表。 */
    public static void sort(List<Track> tracks, int sort) {
        Collections.sort(tracks, new TrackComparator(sort));
    }

    private static void walk(Context ctx, Uri treeUri, String docId, String rel, int depth,
                             List<Track> out, Map<String, String> lrc, boolean recursive) {
        if (depth > 32) {
            return;
        }
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(children,
                    new String[]{
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE,
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                    null, null, null);
            if (c == null) {
                return;
            }
            while (c.moveToNext()) {
                // 单行解析失败只跳过这一行：以前整段 try 包着循环，
                // 一条脏数据会把整个目录（含后面的文件）全部丢掉
                try {
                    String id = c.getString(0);
                    String name = c.getString(1);
                    String mime = c.getString(2);
                    long modified = c.getLong(3);
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        if (!recursive) {
                            continue;
                        }
                        String childRel = rel.isEmpty() ? name : rel + "/" + name;
                        walk(ctx, treeUri, id, childRel, depth + 1, out, lrc, recursive);
                    } else if (name != null && name.toLowerCase(Locale.US).endsWith(".lrc")) {
                        Uri uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                        lrc.put(lrcKey(rel, name), uri.toString());
                    } else if (name != null && isAudio(name, mime)) {
                        Uri uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                        out.add(new Track(uri.toString(), name, rel, modified));
                    }
                } catch (Throwable ignoreRow) {
                    // 跳过这一行，继续扫后面的
                }
            }
        } catch (Throwable ignore) {
            // 单个子目录不可读时跳过，不影响其他目录
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    /** 目录 + 去扩展名的小写文件名，用于把 .lrc 与音频配对。 */
    private static String lrcKey(String folder, String fileName) {
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        return folder + "\u0001" + base.toLowerCase(Locale.US);
    }

    private static boolean isAudio(String name, String mime) {
        if (mime != null && mime.startsWith("audio/")) {
            return true;
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return false;
        }
        return EXT.contains(name.substring(dot + 1).toLowerCase(Locale.US));
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * 自然排序比较：连续数字按数值比较（"第2讲" &lt; "第10讲"），其余按忽略大小写比较。
     * 纯中文名仍是按码点比较（不做拼音排序）。
     */
    static int compareCourseNames(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (isAsciiDigit(ca) && isAsciiDigit(cb)) {
                int iEnd = i;
                while (iEnd < a.length() && isAsciiDigit(a.charAt(iEnd))) {
                    iEnd++;
                }
                int jEnd = j;
                while (jEnd < b.length() && isAsciiDigit(b.charAt(jEnd))) {
                    jEnd++;
                }
                int iNum = i;
                while (iNum < iEnd && a.charAt(iNum) == '0') {
                    iNum++;
                }
                int jNum = j;
                while (jNum < jEnd && b.charAt(jNum) == '0') {
                    jNum++;
                }
                int lenCmp = Integer.compare(iEnd - iNum, jEnd - jNum);
                if (lenCmp != 0) {
                    return lenCmp;
                }
                while (iNum < iEnd) {
                    int d = a.charAt(iNum) - b.charAt(jNum);
                    if (d != 0) {
                        return d;
                    }
                    iNum++;
                    jNum++;
                }
                i = iEnd;
                j = jEnd;
            } else {
                int d = Character.toLowerCase(ca) - Character.toLowerCase(cb);
                if (d != 0) {
                    return d;
                }
                i++;
                j++;
            }
        }
        int rest = Integer.compare(a.length() - i, b.length() - j);
        return rest != 0 ? rest : a.compareTo(b);
    }

    private static final class TrackComparator implements Comparator<Track> {
        private final int sort;

        private TrackComparator(int sort) {
            this.sort = sort;
        }

        @Override
        public int compare(Track a, Track b) {
            switch (sort) {
                case Store.SORT_NAME_DESC:
                    return b.name.compareToIgnoreCase(a.name);
                case Store.SORT_DATE_NEW:
                    return Long.compare(b.lastModified, a.lastModified);
                case Store.SORT_DATE_OLD:
                    return Long.compare(a.lastModified, b.lastModified);
                case Store.SORT_PATH:
                    int c = a.folder.compareToIgnoreCase(b.folder);
                    if (c != 0) {
                        return c;
                    }
                    return a.name.compareToIgnoreCase(b.name);
                case Store.SORT_LENGTH:
                    // 「编号」按自然排序：第2讲 排在 第10讲 前面
                    c = compareCourseNames(a.name, b.name);
                    if (c != 0) {
                        return c;
                    }
                    return a.name.compareToIgnoreCase(b.name);
                case Store.SORT_NAME_ASC:
                default:
                    return a.name.compareToIgnoreCase(b.name);
            }
        }
    }
}
