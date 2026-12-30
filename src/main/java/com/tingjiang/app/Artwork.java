package com.tingjiang.app.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * 封面解码与缓存。解码在后台线程完成，结果按 uri 缓存；
 * 没有封面的文件记入 EMPTY，避免每次刷新都重新解析文件。
 */
public final class Artwork {

    private static final int TARGET_PX = 1200;
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(20 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value == null ? 0 : value.getByteCount();
                }
            };
    private static final HashSet<String> EMPTY = new HashSet<String>();
    /** 空封面 uri 集合上限：只用来省重复解析，不能无限增长。 */
    private static final int EMPTY_MAX = 20000;
    private static final HashMap<String, List<Cb>> WAITERS =
            new HashMap<String, List<Cb>>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Cb {
        void onArt(Bitmap bmp);
    }

    private Artwork() {
    }

    public static Bitmap cached(String uri) {
        return uri == null ? null : CACHE.get(uri);
    }

    public static boolean knownEmpty(String uri) {
        if (uri == null) {
            return false;
        }
        synchronized (EMPTY) {
            return EMPTY.contains(uri);
        }
    }

    /** 异步取封面：有缓存立即回调，否则后台解析；同一 uri 的并发请求合并。 */
    public static void loadAsync(final Context ctx, final String uri, final Cb cb) {
        if (uri == null) {
            if (cb != null) {
                cb.onArt(null);
            }
            return;
        }
        final Bitmap hit = CACHE.get(uri);
        if (hit != null) {
            if (cb != null) {
                cb.onArt(hit);
            }
            return;
        }
        if (knownEmpty(uri)) {
            if (cb != null) {
                cb.onArt(null);
            }
            return;
        }
        boolean start = false;
        synchronized (WAITERS) {
            List<Cb> list = WAITERS.get(uri);
            if (list == null) {
                list = new ArrayList<Cb>();
                WAITERS.put(uri, list);
                start = true;
            }
            if (cb != null) {
                list.add(cb);
            }
        }
        if (!start) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = null;
                try {
                    bmp = decode(ctx, uri);
                } catch (Throwable ignored) {
                }
                if (bmp != null) {
                    CACHE.put(uri, bmp);
                } else {
                    synchronized (EMPTY) {
                        if (EMPTY.size() >= EMPTY_MAX) {
                            EMPTY.clear();
                        }
                        EMPTY.add(uri);
                    }
                }
                final Bitmap result = bmp;
                final List<Cb> waiters;
                synchronized (WAITERS) {
                    waiters = WAITERS.remove(uri);
                }
                if (waiters != null && !waiters.isEmpty()) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            for (Cb c : waiters) {
                                try {
                                    c.onArt(result);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });
                }
            }
        }, "artwork").start();
    }

    /** 同步解码（供服务在后台线程调用）。 */
    public static Bitmap decode(Context ctx, String uri) {
        final Bitmap hit = CACHE.get(uri);
        if (hit != null) {
            return hit;
        }
        final Tags tags = Tags.read(ctx, uri);
        final byte[] pic = tags.picture;
        if (pic == null || pic.length == 0) {
            return null;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int scale = 1;
            int max = Math.max(o.outWidth, o.outHeight);
            while (max / (scale * 2) >= TARGET_PX) {
                scale *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = scale;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeByteArray(pic, 0, pic.length, opts);
            if (b != null && Math.max(b.getWidth(), b.getHeight()) > TARGET_PX * 3 / 2) {
                int tw = b.getWidth();
                int th = b.getHeight();
                float f = (float) (TARGET_PX * 3 / 2) / Math.max(tw, th);
                b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(tw * f)),
                        Math.max(1, Math.round(th * f)), true);
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 小尺寸版本（通知栏用），不到 512px 的不再缩放。 */
    public static Bitmap scaled(Context ctx, String uri, int px) {
        final Bitmap b = decode(ctx, uri);
        if (b == null) {
            return null;
        }
        final int max = Math.max(b.getWidth(), b.getHeight());
        if (max <= px) {
            return b;
        }
        final float f = (float) px / max;
        try {
            return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                    Math.max(1, Math.round(b.getHeight() * f)), true);
        } catch (Throwable t) {
            return b;
        }
    }
}
