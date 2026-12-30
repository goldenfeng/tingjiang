package com.tingjiang.app.player;

import android.content.Context;
import android.content.SharedPreferences;

/** 统一的持久化入口：目录、上次播放位置、播放速度、排序方式。 */
public final class Store {

    private static final String PREF_NAME = "local_player_prefs";

    public static final String KEY_TREE_LABEL = "tree_label";
    public static final String KEY_LAST_URI = "last_uri";
    public static final String KEY_LAST_POS = "last_pos";
    public static final String KEY_LAST_INDEX = "last_index";
    public static final String KEY_SPEED = "speed";
    public static final String KEY_SORT = "sort";
    public static final String KEY_MIXED_SORT = "mixed_sort";

    public static final int SORT_NAME_ASC = 0;
    public static final int SORT_NAME_DESC = 1;
    public static final int SORT_DATE_NEW = 2;
    public static final int SORT_DATE_OLD = 3;
    public static final int SORT_PATH = 4;
    public static final int SORT_LENGTH = 5;
    /** 自定义顺序（用户拖动排序）。 */
    public static final int SORT_CUSTOM = 6;

    public static final String KEY_EXCLUDED = "excluded_uris";
    public static final String KEY_CUSTOM_ORDER = "custom_order";
    /** 远端目录（WebDAV/Samba）：type \0 base \0 user \0 加密后的密码 \0 是否递归。 */
    private static final String KEY_REMOTE_FOLDERS = "remote_folders";

    public static final int THEME_FOLLOW_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;
    public static final String KEY_THEME = "theme";

    public static final String KEY_THEME_COLOR = "theme_color";
    /** 已添加目录：uri | 是否递归 列表。 */
    public static final String KEY_FOLDERS = "folders";
    /** 当前勾选加入播放列表的目录 uri 集合。 */
    public static final String KEY_ACTIVE_FOLDERS = "active_folders";
    /** 每个已添加目录各自的播放记忆（当前曲目 uri + 位置 + 索引）。 */
    public static final String KEY_PER_FOLDER_POS = "per_folder_pos";
    /** 6 套动态配色（0-5），默认 1（蓝）。 */
    public static final int[] THEME_COLORS = {0, 1, 2, 3, 4, 5};

    /** 默认应用版本号（无 version.txt 时回退使用）。 */
    public static final String DEFAULT_VERSION = "1.17";

    private Store() {
    }

    public static SharedPreferences get(Context c) {
        return c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    /** 记忆播放进度（service 每秒写一次，退出后仍可恢复）。 */
    public static void savePosition(Context c, String uri, int index, int positionMs) {
        get(c).edit()
                .putString(KEY_LAST_URI, uri)
                .putInt(KEY_LAST_INDEX, index)
                .putInt(KEY_LAST_POS, Math.max(0, positionMs))
                .apply();
    }

    public static void saveSpeed(Context c, float speed) {
        get(c).edit().putFloat(KEY_SPEED, speed).apply();
    }

    public static float loadSpeed(Context c) {
        return get(c).getFloat(KEY_SPEED, 1.0f);
    }

    public static void saveSort(Context c, int sort) {
        get(c).edit().putInt(KEY_SORT, sort).apply();
    }

    public static int loadSort(Context c) {
        int s = get(c).getInt(KEY_SORT, SORT_NAME_ASC);
        if (s < SORT_NAME_ASC || s > SORT_CUSTOM) {
            return SORT_NAME_ASC;
        }
        return s;
    }

    /** true = 所有已选目录的文件混合在一起排序；false = 各目录内部单独排序后按目录顺序拼接。 */
    public static void saveMixedSort(Context c, boolean mixed) {
        get(c).edit().putBoolean(KEY_MIXED_SORT, mixed).apply();
    }

    public static boolean loadMixedSort(Context c) {
        return get(c).getBoolean(KEY_MIXED_SORT, true);
    }

    /** 已从列表排除的曲目 uri 集合（按 uri 记住，重命名后仍有效）。 */
    public static java.util.Set<String> loadExcluded(Context c) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        String raw = get(c).getString(KEY_EXCLUDED, "");
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split("\n")) {
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    public static void saveExcluded(Context c, java.util.Set<String> set) {
        StringBuilder sb = new StringBuilder();
        if (set != null) {
            for (String s : set) {
                if (s != null && !s.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(s);
                }
            }
        }
        get(c).edit().putString(KEY_EXCLUDED, sb.toString()).apply();
    }

    /** 自定义排序：按 uri 顺序保存。 */
    public static java.util.List<String> loadCustomOrder(Context c) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        String raw = get(c).getString(KEY_CUSTOM_ORDER, "");
        if (raw != null && !raw.isEmpty()) {
            for (String s : raw.split("\n")) {
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    public static void saveCustomOrder(Context c, java.util.List<String> order) {
        StringBuilder sb = new StringBuilder();
        if (order != null) {
            for (String s : order) {
                if (s != null && !s.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(s);
                }
            }
        }
        get(c).edit().putString(KEY_CUSTOM_ORDER, sb.toString()).apply();
    }

    public static void saveTheme(Context c, int theme) {
        get(c).edit().putInt(KEY_THEME, theme).apply();
    }

    public static int loadTheme(Context c) {
        int t = get(c).getInt(KEY_THEME, THEME_FOLLOW_SYSTEM);
        if (t < THEME_FOLLOW_SYSTEM || t > THEME_DARK) {
            return THEME_FOLLOW_SYSTEM;
        }
        return t;
    }

    public static void saveThemeColor(Context c, int colorIndex) {
        get(c).edit().putInt(KEY_THEME_COLOR, colorIndex).apply();
    }

    public static int loadThemeColor(Context c) {
        int v = get(c).getInt(KEY_THEME_COLOR, 1);
        if (v < 0 || v >= THEME_COLORS.length) {
            return 1;
        }
        return v;
    }

    // ------------------------------------------------------------ 目录管理

    /** 一个已添加的目录：uri + 是否包含子文件夹。 */
    public static final class Folder {
        public final String uri;
        public final boolean recursive;

        public Folder(String uri, boolean recursive) {
            this.uri = uri;
            this.recursive = recursive;
        }
    }

    /** 已添加目录列表（保持添加顺序）。 */
    public static java.util.List<Folder> loadFolders(Context c) {
        java.util.List<Folder> out = new java.util.ArrayList<Folder>();
        String raw = get(c).getString(KEY_FOLDERS, "");
        if (raw == null) {
            return out;
        }
        for (String s : raw.split("\n")) {
            if (s == null || s.isEmpty()) {
                continue;
            }
            int sep = s.lastIndexOf('|');
            String uri = sep >= 0 ? s.substring(0, sep) : s;
            boolean recursive = true;
            if (sep >= 0) {
                recursive = !"0".equals(s.substring(sep + 1));
            }
            out.add(new Folder(uri, recursive));
        }
        return out;
    }

    public static void saveFolders(Context c, java.util.List<Folder> folders) {
        StringBuilder sb = new StringBuilder();
        if (folders != null) {
            for (Folder f : folders) {
                if (f == null || f.uri == null || f.uri.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(f.uri).append('|').append(f.recursive ? '1' : '0');
            }
        }
        get(c).edit().putString(KEY_FOLDERS, sb.toString()).apply();
    }

    /** 当前勾选（加入播放列表）的目录 uri 集合；null 表示未初始化（全部勾选）。 */
    public static java.util.Set<String> loadActiveFolders(Context c) {
        String raw = get(c).getString(KEY_ACTIVE_FOLDERS, "");
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        java.util.Set<String> out = new java.util.HashSet<String>();
        for (String s : raw.split("\n")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    public static void saveActiveFolders(Context c, java.util.Set<String> uris) {
        StringBuilder sb = new StringBuilder();
        if (uris != null) {
            for (String s : uris) {
                if (s != null && !s.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(s);
                }
            }
        }
        get(c).edit().putString(KEY_ACTIVE_FOLDERS, sb.toString()).apply();
    }

    // ------------------------------------------------------------ 远端目录

    /** 一个远端目录：WebDAV(type=1) / Samba(type=2) + 地址 + 账号密码 + 是否递归。 */
    public static final class RemoteFolder {
        public final String base;
        public final String user;
        public final String pass;
        public final boolean recursive;
        public final int type;

        public RemoteFolder(String base, String user, String pass, boolean recursive, int type) {
            this.base = base;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.recursive = recursive;
            this.type = type;
        }
    }

    /** 远端目录列表（保持添加顺序）。密码落盘前用 Keystore 里的 AES 密钥加密。 */
    public static java.util.List<RemoteFolder> loadRemoteFolders(Context c) {
        java.util.List<RemoteFolder> out = new java.util.ArrayList<RemoteFolder>();
        String raw = get(c).getString(KEY_REMOTE_FOLDERS, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            if (line == null || line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\u0000", -1);
            if (parts.length < 5) {
                continue;
            }
            int type;
            try {
                type = Integer.parseInt(parts[0]);
            } catch (Throwable t) {
                type = 0;
            }
            out.add(new RemoteFolder(parts[1], parts[2], decrypt(parts[3]), "1".equals(parts[4]), type));
        }
        return out;
    }

    public static void saveRemoteFolders(Context c, java.util.List<RemoteFolder> list) {
        StringBuilder sb = new StringBuilder();
        if (list != null) {
            for (RemoteFolder f : list) {
                if (f == null || f.base == null || f.base.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(f.type).append('\u0000')
                  .append(f.base).append('\u0000')
                  .append(f.user == null ? "" : f.user).append('\u0000')
                  .append(encrypt(f.pass)).append('\u0000')
                  .append(f.recursive ? '1' : '0');
            }
        }
        get(c).edit().putString(KEY_REMOTE_FOLDERS, sb.toString()).apply();
    }

    // ---- 密码加密：Android Keystore 里的 AES/GCM 密钥，App 私有，其他 App/备份都拿不到明文 ----

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "tj_remote_pw_v1";
    private static final String ENC_PREFIX = "v1:";

    private static javax.crypto.SecretKey secretKey() throws Exception {
        java.security.KeyStore ks = java.security.KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            java.security.Key k = ks.getKey(KEY_ALIAS, null);
            if (k instanceof javax.crypto.SecretKey) {
                return (javax.crypto.SecretKey) k;
            }
        }
        javax.crypto.KeyGenerator kg = javax.crypto.KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        kg.init(new android.security.keystore.KeyGenParameterSpec.Builder(KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return "";
        }
        try {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            return ENC_PREFIX + android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP)
                    + ":" + android.util.Base64.encodeToString(ct, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            // Keystore 异常时不能把密码写坏：退回明文（老格式，读取时会原样返回）
            return plain;
        }
    }

    private static String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        if (!stored.startsWith(ENC_PREFIX)) {
            return stored; // 旧版本存的明文
        }
        try {
            String body = stored.substring(ENC_PREFIX.length());
            int sep = body.indexOf(':');
            if (sep <= 0) {
                return "";
            }
            byte[] iv = android.util.Base64.decode(body.substring(0, sep), android.util.Base64.NO_WRAP);
            byte[] ct = android.util.Base64.decode(body.substring(sep + 1), android.util.Base64.NO_WRAP);
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey(),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------------------------------------------------- 每个目录的播放记忆

    /** 单个目录内的播放记忆：当前曲目、在列表中的位置、播放进度。 */
    public static final class FolderPosition {
        public String uri;       // 曲目 uri
        public int index;        // 曲目在列表中的下标
        public int positionMs;   // 播放进度

        public FolderPosition() {
        }

        public FolderPosition(String uri, int index, int positionMs) {
            this.uri = uri;
            this.index = index;
            this.positionMs = positionMs;
        }
    }

    private static java.util.HashMap<String, FolderPosition> loadFolderPositionsMap(Context c) {
        java.util.HashMap<String, FolderPosition> out =
                new java.util.HashMap<String, FolderPosition>();
        String raw = get(c).getString(KEY_PER_FOLDER_POS, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            if (line == null || line.isEmpty()) {
                continue;
            }
            // folderUri \u0000 trackUri \u0000 index \u0000 positionMs
            String[] parts = line.split("\u0000", -1);
            if (parts.length < 4) {
                continue;
            }
            int idx = 0;
            int pos = 0;
            try {
                idx = Integer.parseInt(parts[2]);
                pos = Integer.parseInt(parts[3]);
            } catch (Throwable ignored) {
            }
            out.put(parts[0], new FolderPosition(parts[1], idx, pos));
        }
        return out;
    }

    /** 某目录（含子文件夹合并键）的播放记忆；没有则返回 null。 */
    public static FolderPosition loadFolderPosition(Context c, String key) {
        return loadFolderPositionsMap(c).get(key);
    }

    /** 保存某目录的播放记忆。 */
    public static void saveFolderPosition(Context c, String key, FolderPosition fp) {
        java.util.HashMap<String, FolderPosition> map = loadFolderPositionsMap(c);
        map.put(key, fp);
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, FolderPosition> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(e.getKey()).append('\u0000')
              .append(e.getValue().uri == null ? "" : e.getValue().uri).append('\u0000')
              .append(e.getValue().index).append('\u0000')
              .append(e.getValue().positionMs);
        }
        get(c).edit().putString(KEY_PER_FOLDER_POS, sb.toString()).apply();
    }

    // ------------------------------------------------------------ 主题

    public static String themeLabel(Context c, int theme) {
        switch (theme) {
            case THEME_LIGHT:
                return "浅色";
            case THEME_DARK:
                return "深色";
            case THEME_FOLLOW_SYSTEM:
            default:
                return "跟随系统";
        }
    }

    /** 根据当前主题设置返回是否使用深色。 */
    public static boolean isDark(Context c, int theme) {
        if (theme == THEME_DARK) {
            return true;
        }
        if (theme == THEME_LIGHT) {
            return false;
        }
        try {
            int mode = c.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String sortLabel(Context c, int sort) {
        switch (sort) {
            case SORT_NAME_ASC:
                return "名称 A→Z";
            case SORT_NAME_DESC:
                return "名称 Z→A";
            case SORT_DATE_NEW:
                return "修改日期 新→旧";
            case SORT_DATE_OLD:
                return "修改日期 旧→新";
            case SORT_PATH:
                return "所在文件夹";
            case SORT_LENGTH:
                return "编号（自然排序）";
            case SORT_CUSTOM:
                return "自定义顺序";
            default:
                return "名称 A→Z";
        }
    }
}
