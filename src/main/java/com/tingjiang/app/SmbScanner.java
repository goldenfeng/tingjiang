package com.tingjiang.app.player;

import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import jcifs.CIFSContext;
import jcifs.smb.SmbFile;

/**
 * Samba（SMB/CIFS）目录扫描。
 * 扫描逻辑与 WebDAV 对齐：结果按目录树展开成 Track，同目录同名 .lrc 作为歌词。
 */
public final class SmbScanner {

    private static final String TAG = "TJSmb";
    private static final int MAX_FILES = 50000;
    private static final int MAX_DEPTH = 256;

    private static final List<String> AUDIO_EXT = Arrays.asList(
            "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr", "mid",
            "mka", "oga", "mp4", "m4v", "3gp", "3g2");

    private final AtomicBoolean cancel = new AtomicBoolean(false);
    private CIFSContext smbCtx;

    public static final class Probe {
        public boolean ok;
        public String message;
    }

    public static final class Result {
        public int errorCount;
        public String lastError;
        public final List<RemoteTrack> tracks = new ArrayList<RemoteTrack>();
        public final Map<String, String> lyricsByUri = new HashMap<String, String>();
    }

    public static final class RemoteTrack {
        public final String uri;
        public final String name;
        public final String folder;
        public final long lastModified;
        public final String lyricsUri;

        public RemoteTrack(String uri, String name, String folder, long lastModified, String lyricsUri) {
            this.uri = uri;
            this.name = name;
            this.folder = folder;
            this.lastModified = lastModified;
            this.lyricsUri = lyricsUri;
        }
    }

    /** 请求取消当前扫描（界面切目录/重扫时调用）。 */
    public void cancel() {
        cancel.set(true);
    }

    /** 探测：只列一层，用来在添加目录时告诉用户"连上了，有几个音频"。 */
    public Probe probe(String base, String user, String pass, int port) {
        Probe p = new Probe();
        String unc = normalizeUnc(base, port);
        SmbFile[] files;
        try {
            smbCtx = SmbClient.context(user, pass);
            files = new SmbFile(unc, smbCtx).listFiles();
        } catch (Exception e) {
            p.ok = false;
            p.message = describe(e);
            Log.w(TAG, "probe fail " + unc + " : " + e);
            return p;
        }
        if (files == null) {
            p.ok = false;
            p.message = "无法列出目录（路径不存在或无权限）";
            return p;
        }
        int audio = 0;
        int dirs = 0;
        for (SmbFile f : files) {
            try {
                if (f.isDirectory()) {
                    dirs++;
                } else if (WebDavScanner.isAudioName(stripSlash(f.getName()))) {
                    audio++;
                }
            } catch (Exception ignored) {
            }
        }
        p.ok = true;
        if (audio > 0) {
            p.message = "连接正常：本层发现 " + audio + " 个音频文件"
                    + (dirs > 0 ? "、" + dirs + " 个子目录" : "");
        } else if (dirs > 0) {
            p.message = "连接正常：本层无音频，但有 " + dirs + " 个子目录（记得勾选「包含子文件夹」）";
        } else {
            p.message = "连接正常，但该目录下没有音频文件";
        }
        return p;
    }

    public Result scan(String base, String user, String pass, int port, boolean recursive) {
        return scan(base, user, pass, port, recursive, null);
    }

    public Result scan(String base, String user, String pass, int port, boolean recursive,
                       WebDavScanner.Progress progress) {
        cancel.set(false);
        Result result = new Result();
        String unc = normalizeUnc(base, port);
        try {
            smbCtx = SmbClient.context(user, pass);
            Log.i(TAG, "scan start unc=" + unc + " user=" + user);
            scanDir(unc, "", result, recursive, progress);
            Log.i(TAG, "scan done files=" + result.tracks.size() + " err=" + result.errorCount);
        } catch (Exception e) {
            Log.w(TAG, "ctx build fail: " + e.getMessage());
            result.errorCount++;
            result.lastError = describe(e);
        }
        return result;
    }

    /** 把 192.168.1.10/music 这类写法补成 smb://192.168.1.10/music/ 。 */
    private static String normalizeUnc(String base, int port) {
        String s = base == null ? "" : base.trim();
        if (s.startsWith("smb://")) {
            s = s.substring(6);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (port > 0 && port != 445) {
            int slash = s.indexOf('/');
            if (slash > 0) {
                s = s.substring(0, slash) + ":" + port + s.substring(slash);
            } else {
                s = s + ":" + port;
            }
        }
        return "smb://" + s + "/";
    }

    private void scanDir(String unc, String rel, Result result, boolean recursive,
                         WebDavScanner.Progress progress) {
        if (cancel.get() || result.tracks.size() >= MAX_FILES) {
            return;
        }
        if (progress != null) {
            progress.onProgress(result.tracks.size(), rel);
        }
        SmbFile[] files;
        try {
            files = new SmbFile(unc, smbCtx).listFiles();
        } catch (Exception e) {
            Log.w(TAG, "listFiles fail " + unc + " : " + e.getMessage());
            result.errorCount++;
            if (result.lastError == null) {
                result.lastError = describe(e);
            }
            return;
        }
        if (files == null) {
            result.errorCount++;
            return;
        }
        // 先把本层的 .lrc 收起来，再遍历文件，这样同层的音频才能配上歌词
        Map<String, String> lrc = new HashMap<String, String>();
        for (SmbFile f : files) {
            try {
                String n = stripSlash(f.getName());
                if (!f.isDirectory() && n.toLowerCase(java.util.Locale.US).endsWith(".lrc")) {
                    lrc.put(n.toLowerCase(java.util.Locale.US), stripSlash(f.toString()));
                }
            } catch (Exception ignored) {
            }
        }
        for (SmbFile f : files) {
            if (cancel.get() || result.tracks.size() >= MAX_FILES) {
                return;
            }
            try {
                if (f.isDirectory()) {
                    String name = stripSlash(f.getName());
                    if (recursive && depth(rel) < MAX_DEPTH && !name.isEmpty()) {
                        scanDir(unc + name + "/", rel + name + "/", result, recursive, progress);
                    }
                } else {
                    addFile(f, rel, result, lrc);
                }
            } catch (Exception e) {
                Log.w(TAG, "entry fail " + f + " : " + e.getMessage());
                result.errorCount++;
            }
        }
    }

    private void addFile(SmbFile f, String rel, Result result, Map<String, String> lrc) {
        try {
            String name = stripSlash(f.getName());
            if (!WebDavScanner.isAudioName(name)) {
                return;
            }
            String lower = name.toLowerCase(java.util.Locale.US);
            int dot = lower.lastIndexOf('.');
            String base = dot > 0 ? lower.substring(0, dot) : lower;
            String lrcUri = lrc.get(base + ".lrc");
            if (lrcUri == null) {
                lrcUri = lrc.get(lower + ".lrc");
            }
            long modified;
            try {
                modified = f.lastModified();
            } catch (Exception e) {
                modified = 0;
            }
            String uri = stripSlash(f.toString());
            result.tracks.add(new RemoteTrack(uri, name, rel, modified, lrcUri));
            if (lrcUri != null) {
                result.lyricsByUri.put(uri, lrcUri);
            }
        } catch (Exception ignored) {
        }
    }

    private static String stripSlash(String s) {
        if (s == null) {
            return "";
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static int depth(String rel) {
        int n = 0;
        for (int i = 0; i < rel.length(); i++) {
            if (rel.charAt(i) == '/') {
                n++;
            }
        }
        return n;
    }

    /** 把 SMB 的异常翻译成用户能看懂的话。 */
    static String describe(Exception e) {
        String name = e.getClass().getName();
        String msg = e.getMessage() == null ? "" : e.getMessage();
        String s = (name + " " + msg).toLowerCase(java.util.Locale.US);
        if (s.contains("authentic") || s.contains("logon failure")
                || s.contains("access denied") || s.contains("access_denied")
                || s.contains("0xc000006d")) {
            return "认证失败：用户名或密码不对";
        }
        if (s.contains("unknownhost") || s.contains("name or service not known")
                || s.contains("failed to connect to server")) {
            return "找不到主机：检查主机名/IP 与 445 端口";
        }
        if (s.contains("connect") || s.contains("timeout") || s.contains("timed out")
                || s.contains("no route")) {
            return "连不上服务器：检查网络、445 端口或共享名";
        }
        if (s.contains("object name not found") || s.contains("0xc0000034")
                || s.contains("not found")) {
            return "共享或路径不存在：检查 host/share 写法";
        }
        return msg.isEmpty() ? e.getClass().getSimpleName() : msg;
    }
}
