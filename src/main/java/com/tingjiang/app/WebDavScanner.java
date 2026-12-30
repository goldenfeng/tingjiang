package com.tingjiang.app.player;

import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import jcifs.SmbConstants;
import jcifs.https.Handler;

/* loaded from: classes.dex */
public final class WebDavScanner {
    private static final List<String> AUDIO_EXT = Arrays.asList("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr", "mid", "mka", "oga", "mp4", "m4v", "3gp", "3g2");
    private static final int MAX_FILES = 50000;
    private static final int RECURSION_LIMIT = 256;
    private static final String TAG = "TJWebDav";
    public String lastError;
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final Set<String> seen = new HashSet();

    public static final class Probe {
        public String message;

        /* renamed from: ok */
        public boolean ok;
    }

    public interface Progress {
        void onProgress(int i, String str);
    }

    public static final class Result {
        public int errorCount;
        public String lastError;
        public final List<RemoteTrack> tracks = new ArrayList();
        public final Map<String, String> lyricsByUri = new HashMap();
    }

    /** 请求取消当前扫描（界面切目录/重扫时调用）。 */
    public void cancel() {
        cancel.set(true);
    }

    public static final class RemoteTrack {
        public final String folder;
        public final long lastModified;
        public final String lyricsUri;
        public final String name;
        public final String uri;

        public RemoteTrack(String str, String str2, String str3, long j, String str4) {
            this.uri = str;
            this.name = str2;
            this.folder = str3;
            this.lastModified = j;
            this.lyricsUri = str4;
        }
    }

    public Probe probe(String str, String str2, String str3) {
        Probe probe = new Probe();
        String normalize = normalize(str);
        String propfind = propfind(normalize, 1, str2, str3);
        int i = 0;
        if (propfind == null) {
            probe.ok = false;
            String str4 = this.lastError;
            if (str4 == null) {
                str4 = "连接失败";
            }
            probe.message = str4;
            return probe;
        }
        int i2 = 0;
        for (Entry entry : parse(propfind, normalize)) {
            if (!sameUrl(entry.url, normalize)) {
                if (entry.isDirectory) {
                    i2++;
                } else if (isAudioName(entry.name)) {
                    i++;
                }
            }
        }
        probe.ok = true;
        if (i > 0) {
            probe.message = "连接正常：本层发现 " + i + " 个音频文件" + (i2 > 0 ? "、" + i2 + " 个子目录" : "");
        } else if (i2 > 0) {
            probe.message = "连接正常：本层无音频，但有 " + i2 + " 个子目录（记得勾选「包含子文件夹」）";
        } else {
            probe.message = "连接正常，但该目录下没有音频文件";
        }
        return probe;
    }

    static boolean isAudioName(String str) {
        String lowerCase;
        int lastIndexOf;
        int i;
        return str != null && (lastIndexOf = (lowerCase = str.toLowerCase(Locale.US)).lastIndexOf(46)) >= 0 && (i = lastIndexOf + 1) < lowerCase.length() && AUDIO_EXT.contains(lowerCase.substring(i));
    }

    public Result scan(String str, String str2, String str3) {
        return scan(str, str2, str3, true);
    }

    public Result scan(String str, String str2, String str3, boolean z) {
        return scan(str, str2, str3, z, null);
    }

    public Result scan(String str, String str2, String str3, boolean z, Progress progress) {
        this.cancel.set(false);
        this.seen.clear();
        this.lastError = null;
        Result result = new Result();
        String normalize = normalize(str);
        Log.i(TAG, "scan start baseUrl=" + normalize + " recursive=" + z);
        scanDir(normalize, "", result, str2, str3, z, progress);
        Log.i(TAG, "scan done files=" + result.tracks.size() + " err=" + result.errorCount);
        return result;
    }

    private static String normalize(String str) {
        String trim = str.trim();
        if (!trim.startsWith("http://") && !trim.startsWith("https://")) {
            trim = "http://" + trim;
        }
        return trim.endsWith("/") ? trim.substring(0, trim.length() - 1) : trim;
    }

    private void scanDir(String str, String str2, Result result, String str3, String str4, boolean z, Progress progress) {
        HashMap hashMap;
        if (this.cancel.get()) {
            return;
        }
        int size = result.tracks.size();
        int i = MAX_FILES;
        if (size >= MAX_FILES) {
            return;
        }
        if (progress != null) {
            progress.onProgress(result.tracks.size(), str2);
        }
        String propfind = propfind(str, 1, str3, str4);
        if (propfind == null) {
            result.errorCount++;
            if (result.lastError == null) {
                result.lastError = this.lastError;
                return;
            }
            return;
        }
        List<Entry> parse = parse(propfind, str);
        HashMap hashMap2 = new HashMap();
        for (Entry entry : parse) {
            if (!entry.isDirectory && entry.name != null && entry.name.toLowerCase(Locale.US).endsWith(".lrc")) {
                hashMap2.put(entry.name.toLowerCase(Locale.US), entry.url);
            }
        }
        for (Entry entry2 : parse) {
            if (this.cancel.get() || result.tracks.size() >= i) {
                return;
            }
            String str5 = entry2.url;
            if (!sameUrl(str5, str) && this.seen.add(str5)) {
                if (entry2.isDirectory) {
                    if (!z || countDepth(str2) >= 256) {
                        hashMap = hashMap2;
                    } else {
                        hashMap = hashMap2;
                        scanDir(entry2.url.endsWith("/") ? entry2.url : entry2.url + "/", str2 + entry2.name + "/", result, str3, str4, z, progress);
                    }
                } else {
                    hashMap = hashMap2;
                    addFile(entry2, str2, result, hashMap);
                }
                hashMap2 = hashMap;
                i = MAX_FILES;
            }
        }
    }

    private static int countDepth(String str) {
        int i = 0;
        for (int i2 = 0; i2 < str.length(); i2++) {
            if (str.charAt(i2) == '/') {
                i++;
            }
        }
        return i;
    }

    private void addFile(Entry entry, String str, Result result, Map<String, String> map) {
        if (isAudioName(entry.name)) {
            result.tracks.add(new RemoteTrack(entry.url, entry.name, str, entry.lastModified, null));
            String lowerCase = entry.name.toLowerCase(Locale.US);
            int lastIndexOf = lowerCase.lastIndexOf(46);
            String str2 = map.get((lastIndexOf > 0 ? lowerCase.substring(0, lastIndexOf) : lowerCase) + ".lrc");
            if (str2 == null) {
                str2 = map.get(lowerCase + ".lrc");
            }
            if (str2 != null) {
                result.lyricsByUri.put(entry.url, str2);
            }
        }
    }

    private static final class Entry {
        boolean isDirectory;
        long lastModified;
        String name;
        String url;

        private Entry() {
        }
    }

    private static List<Entry> parse(String str, String str2) {
        ArrayList arrayList = new ArrayList();
        String[] split = str.split("(?i)<[a-z0-9]{0,4}:?response[ >]", -1);
        for (int i = 1; i < split.length; i++) {
            String str3 = split[i];
            String tag = tag(str3, "href");
            if (tag != null && !tag.isEmpty()) {
                boolean isCollection = isCollection(str3);
                String lastSegment = lastSegment(tag);
                String tag2 = tag(str3, "getlastmodified");
                long parseHttpDate = tag2 != null ? parseHttpDate(tag2) : 0L;
                Entry entry = new Entry();
                entry.name = lastSegment;
                entry.url = absolute(tag, str2);
                entry.isDirectory = isCollection;
                entry.lastModified = parseHttpDate;
                arrayList.add(entry);
            }
        }
        return arrayList;
    }

    private static String lastSegment(String str) {
        int i;
        int indexOf = str.indexOf(63);
        if (indexOf >= 0) {
            str = str.substring(0, indexOf);
        }
        while (str.length() > 1 && str.endsWith("/")) {
            str = str.substring(0, str.length() - 1);
        }
        int lastIndexOf = str.lastIndexOf(47);
        if (lastIndexOf >= 0 && (i = lastIndexOf + 1) < str.length()) {
            str = str.substring(i);
        }
        return urlDecode(str);
    }

    private static String tag(String str, String str2) {
        Matcher matcher = Pattern.compile("(?:[a-z]{0,4}:)?\\b" + str2 + "\\b[^>]*>([^<]*)</(?:[a-z]{0,4}:)?\\b" + str2 + "\\b", 2).matcher(str);
        if (matcher.find()) {
            return matcher.group(1);
        }
        if (!Pattern.compile("(?:[a-z]{0,4}:)?\\b" + str2 + "\\b[^>]*/?>", 2).matcher(str).find()) {
            return "";
        }
        Matcher matcher2 = Pattern.compile(">([^<]*)<(?:[a-z]{0,4}:)?\\b" + str2 + "\\b", 2).matcher(str);
        return matcher2.find() ? matcher2.group(1) : "";
    }

    private static long parseHttpDate(String str) {
        if (str == null || str.isEmpty()) {
            return 0L;
        }
        try {
            try {
                SimpleDateFormat simpleDateFormat = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US);
                simpleDateFormat.setTimeZone(TimeZone.getTimeZone("GMT"));
                return simpleDateFormat.parse(str).getTime();
            } catch (Exception unused) {
                return 0L;
            }
        } catch (Exception unused2) {
            return Instant.parse(str).toEpochMilli();
        }
    }

    private static boolean isCollection(String str) {
        Matcher matcher = Pattern.compile("<(?:[A-Za-z0-9]+:)?resourcetype[^>]*>(.*?)</(?:[A-Za-z0-9]+:)?resourcetype>", 34).matcher(str);
        if (matcher.find()) {
            String group = matcher.group(1);
            return group != null && group.toLowerCase(Locale.US).contains("collection");
        }
        String tag = tag(str, "iscollection");
        if (tag == null || !tag.toLowerCase(Locale.US).contains("true")) {
            return tag(str, "isresource").contains("/#folder");
        }
        return true;
    }

    private static boolean sameUrl(String str, String str2) {
        if (str == null || str2 == null) {
            return false;
        }
        if (str.endsWith("/")) {
            str = str.substring(0, str.length() - 1);
        }
        if (str2.endsWith("/")) {
            str2 = str2.substring(0, str2.length() - 1);
        }
        return str.equals(str2);
    }

    private static String absolute(String str, String str2) {
        if (str.startsWith("http://") || str.startsWith("https://")) {
            return str;
        }
        try {
            return URI.create(str2).resolve(str).toString();
        } catch (Exception unused) {
            return str;
        }
    }

    private static String urlDecode(String str) {
        int i;
        try {
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            int i2 = 0;
            while (i2 < str.length()) {
                char charAt = str.charAt(i2);
                if (charAt == '%' && (i = i2 + 2) < str.length()) {
                    int digit = Character.digit(str.charAt(i2 + 1), 16);
                    int digit2 = Character.digit(str.charAt(i), 16);
                    if (digit >= 0 && digit2 >= 0) {
                        byteArrayOutputStream.write((digit << 4) + digit2);
                        i2 = i;
                        i2++;
                    }
                }
                byte[] bytes = String.valueOf(charAt).getBytes("UTF-8");
                byteArrayOutputStream.write(bytes, 0, bytes.length);
                i2++;
            }
            return new String(byteArrayOutputStream.toByteArray(), "UTF-8");
        } catch (Exception unused) {
            return str;
        }
    }

    private static final class Resp {
        byte[] body;
        int code;
        String location;

        private Resp() {
            this.body = new byte[0];
        }
    }

    private static Resp send(String str, String str2, String str3, String str4, int i, byte[] bArr) throws Exception {
        Socket socket;
        URL url = new URL(str2);
        boolean equalsIgnoreCase = "https".equalsIgnoreCase(url.getProtocol());
        String host = url.getHost();
        int port = url.getPort();
        int i2 = Handler.DEFAULT_HTTPS_PORT;
        int port2 = port > 0 ? url.getPort() : equalsIgnoreCase ? 443 : 80;
        String file = url.getFile();
        if (file == null || file.isEmpty()) {
            file = "/";
        }
        if (equalsIgnoreCase) {
            // 先建普通 TCP（带 8s 连接超时），再升级 TLS 并校验主机名。
            // 原实现用 SSLSocketFactory.createSocket(host,port) 且没做 endpoint identification，
            // 等于不校验证书主机名（可被中间人），而且没有连接超时。
            java.net.Socket raw = new java.net.Socket();
            raw.connect(new InetSocketAddress(host, port2), 8000);
            javax.net.ssl.SSLSocket ssl = (javax.net.ssl.SSLSocket)
                    ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port2, true);
            javax.net.ssl.SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(params);
            ssl.startHandshake();
            socket = ssl;
        } else {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port2), 8000);
        }
        socket.setSoTimeout(SmbConstants.DEFAULT_RESPONSE_TIMEOUT);
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(str);
            sb.append(' ');
            sb.append(file);
            sb.append(" HTTP/1.1\r\nHost: ");
            sb.append(host);
            if (url.getPort() > 0) {
                int port3 = url.getPort();
                if (!equalsIgnoreCase) {
                    i2 = 80;
                }
                if (port3 != i2) {
                    sb.append(':');
                    sb.append(port2);
                }
            }
            sb.append("\r\nUser-Agent: TJPlayer/1.0\r\nAccept: */*\r\nConnection: close\r\n");
            if (i >= 0) {
                sb.append("Depth: ");
                sb.append(i);
                sb.append("\r\n");
            }
            if (bArr != null && bArr.length > 0) {
                sb.append("Content-Type: application/xml; charset=utf-8\r\n");
            }
            if (bArr != null) {
                sb.append("Content-Length: ");
                sb.append(bArr.length);
                sb.append("\r\n");
            }
            if (str3 != null && !str3.trim().isEmpty()) {
                sb.append("Authorization: Basic ");
                sb.append(Base64(str3 + ":" + (str4 == null ? "" : str4)));
                sb.append("\r\n");
            }
            sb.append("\r\n");
            OutputStream outputStream = socket.getOutputStream();
            outputStream.write(sb.toString().getBytes("UTF-8"));
            if (bArr != null) {
                outputStream.write(bArr);
            }
            outputStream.flush();
            BufferedInputStream bufferedInputStream = new BufferedInputStream(socket.getInputStream());
            String readLine = readLine(bufferedInputStream);
            Resp resp = new Resp();
            if (readLine == null) {
                throw new IOException("空响应");
            }
            String[] split = readLine.split(" ");
            resp.code = split.length > 1 ? Integer.parseInt(split[1].trim()) : 0;
            int i3 = -1;
            boolean z = false;
            while (true) {
                String readLine2 = readLine(bufferedInputStream);
                if (readLine2 == null || readLine2.isEmpty()) {
                    break;
                }
                int indexOf = readLine2.indexOf(58);
                if (indexOf > 0) {
                    String lowerCase = readLine2.substring(0, indexOf).trim().toLowerCase(Locale.US);
                    String trim = readLine2.substring(indexOf + 1).trim();
                    if (lowerCase.equals("content-length")) {
                        try {
                            i3 = Integer.parseInt(trim);
                        } catch (Exception unused) {
                        }
                    } else if (lowerCase.equals("transfer-encoding") && trim.toLowerCase(Locale.US).contains("chunked")) {
                        z = true;
                    } else if (lowerCase.equals("location")) {
                        resp.location = trim;
                    }
                }
            }
            if (!"HEAD".equals(str) && resp.code != 204 && resp.code != 304) {
                ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
                if (!z) {
                    if (i3 < 0) {
                        byte[] bArr2 = new byte[8192];
                        do {
                            int read = bufferedInputStream.read(bArr2);
                            if (read <= 0) {
                                break;
                            }
                            byteArrayOutputStream.write(bArr2, 0, read);
                        } while (byteArrayOutputStream.size() <= 8000000);
                    } else {
                        byte[] bArr3 = new byte[8192];
                        while (i3 > 0) {
                            int read2 = bufferedInputStream.read(bArr3, 0, Math.min(8192, i3));
                            if (read2 <= 0) {
                                break;
                            }
                            byteArrayOutputStream.write(bArr3, 0, read2);
                            i3 -= read2;
                        }
                    }
                } else {
                    while (true) {
                        String readLine3 = readLine(bufferedInputStream);
                        if (readLine3 == null) {
                            break;
                        }
                        int indexOf2 = readLine3.indexOf(59);
                        if (indexOf2 >= 0) {
                            readLine3 = readLine3.substring(0, indexOf2);
                        }
                        String trim2 = readLine3.trim();
                        if (!trim2.isEmpty()) {
                            try {
                                int parseInt = Integer.parseInt(trim2, 16);
                                if (parseInt == 0) {
                                    break;
                                }
                                int min = Math.min(parseInt, 65536);
                                byte[] bArr4 = new byte[min];
                                while (parseInt > 0) {
                                    int read3 = bufferedInputStream.read(bArr4, 0, Math.min(min, parseInt));
                                    if (read3 <= 0) {
                                        break;
                                    }
                                    byteArrayOutputStream.write(bArr4, 0, read3);
                                    parseInt -= read3;
                                }
                                readLine(bufferedInputStream);
                                if (byteArrayOutputStream.size() > 8000000) {
                                    break;
                                }
                            } catch (Exception unused2) {
                            }
                        }
                    }
                }
                resp.body = byteArrayOutputStream.toByteArray();
                return resp;
            }
            try {
                socket.close();
            } catch (Exception unused3) {
            }
            return resp;
        } finally {
            try {
                socket.close();
            } catch (Exception unused4) {
            }
        }
    }

    private static String readLine(InputStream inputStream) throws Exception {
        int read;
        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        do {
            read = inputStream.read();
            if (read == -1 || read == 10) {
                break;
            }
            if (read != 13) {
                byteArrayOutputStream.write(read);
            }
        } while (byteArrayOutputStream.size() <= 16384);
        if (read == -1 && byteArrayOutputStream.size() == 0) {
            return null;
        }
        return new String(byteArrayOutputStream.toByteArray(), "UTF-8");
    }

    private String propfind(String str, int i, String str2, String str3) {
        byte[] bytes = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:allprop/></d:propfind>".getBytes(Charset.forName("UTF-8"));
        String str4 = str;
        for (int i2 = 0; i2 < 4; i2++) {
            try {
                Resp send = send("PROPFIND", str4, str2, str3, i, bytes);
                if ((send.code == 301 || send.code == 302 || send.code == 303 || send.code == 307 || send.code == 308) && send.location != null && !send.location.isEmpty()) {
                    str4 = absolute(send.location, str4);
                    Log.i(TAG, "propfind redirect -> " + str4);
                } else {
                    if (send.code == 404) {
                        this.lastError = "HTTP 404 路径不存在（检查地址）";
                        return null;
                    }
                    if (send.code != 401 && send.code != 403) {
                        if (send.code >= 200 && send.code < 300) {
                            if (send.body.length == 0) {
                                this.lastError = "服务器返回空内容（可能该路径不是 WebDAV 目录）";
                                return null;
                            }
                            return new String(send.body, "UTF-8");
                        }
                        this.lastError = "HTTP " + send.code + " @ " + str4;
                        return null;
                    }
                    this.lastError = "HTTP " + send.code + " 认证失败（账号或密码不对）";
                    return null;
                }
            } catch (ConnectException unused) {
                this.lastError = "连不上服务器：检查地址与端口";
                Log.w(TAG, "propfind refused " + str4);
                return null;
            } catch (SocketTimeoutException unused2) {
                this.lastError = "连接超时：检查网络、端口或服务器状态";
                Log.w(TAG, "propfind timeout " + str4);
                return null;
            } catch (UnknownHostException unused3) {
                this.lastError = "找不到主机：检查地址里的主机名/IP";
                Log.w(TAG, "propfind unknown host " + str4);
                return null;
            } catch (SSLException e) {
                this.lastError = "TLS 证书不受信任或被拒绝：" + e.getMessage();
                Log.w(TAG, "propfind TLS " + str4 + " : " + String.valueOf(e));
                return null;
            } catch (Exception e2) {
                this.lastError = e2.getClass().getSimpleName() + (e2.getMessage() == null ? "" : ": " + e2.getMessage());
                Log.w(TAG, "propfind fail " + str4 + " : " + String.valueOf(e2));
                return null;
            }
        }
        this.lastError = "重定向次数过多";
        return null;
    }

    private static String Base64(String str) {
        return Base64.getEncoder().encodeToString(str.getBytes(Charset.forName("UTF-8")));
    }
}
