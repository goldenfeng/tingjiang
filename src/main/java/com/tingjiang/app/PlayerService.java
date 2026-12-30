package com.tingjiang.app.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 后台播放服务：MediaPlayer + MediaSession + 前台通知（MediaStyle）。
 * 通知栏可控制播放/暂停/上下首，点击通知回到播放界面；
 * 锁屏同步显示媒体控制面板，息屏后继续播放。
 */
public class PlayerService extends Service {

    public static final String ACTION_TOGGLE = "com.tingjiang.app.player.TOGGLE";
    public static final String ACTION_NEXT = "com.tingjiang.app.player.NEXT";
    public static final String ACTION_PREV = "com.tingjiang.app.player.PREV";
    public static final String ACTION_STOP = "com.tingjiang.app.player.STOP";
    public static final String EXTRA_SHOW_SPEED = "com.tingjiang.app.player.extra.SHOW_SPEED";

    private static final String CHANNEL_ID = "playback";
    private static final int NOTIF_ID = 1001;
    /** 暂停/无曲目超过这个时间就撤掉前台通知，避免通知栏永久挂着一条。 */
    private static final long IDLE_DROP_FOREGROUND_MS = 5 * 60 * 1000L;

    public class LocalBinder extends Binder {
        public PlayerService getService() {
            return PlayerService.this;
        }
    }

    private final IBinder binder = new LocalBinder();

    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    /** 因来电等焦点丢失而暂停时记录原播放状态，拿到焦点后自动恢复。 */
    private boolean wasPlayingBeforeFocusLoss = false;
    private long focusLossPositionMs = 0;
    private Handler handler;

    private final List<Track> playlist = new ArrayList<Track>();
    private Track current;
    private int index = -1;
    private float speed = 1.0f;
    private boolean prepared;
    private boolean playing;
    private boolean inForeground;
    private int pendingSeekMs;
    private boolean pendingAutoPlay;
    /** 当前目录组合的播放记忆键（由 MainActivity 设置），持久化播放进度用。 */
    private String folderKey;
    private int durationMs;
    /** 当前曲目封面（通知栏大图标 / 锁屏背景），随曲目切换异步加载。 */
    private Bitmap artwork;
    /** 通知/锁屏用的小图：Bitmap 走 Binder，必须压到 512px 以内防止 TransactionTooLarge。 */
    private Bitmap artworkSmall;
    private String artworkUri = "";
    /** 当前曲目用的远端数据源（SMB / WebDAV），切换曲目时要关掉。 */
    private SmbMediaDataSource smbSource;
    private WebDavMediaDataSource webdavSource;
    /** 待提示的播放错误（由 MainActivity 每 500ms 轮询取走）。 */
    private String pendingError;
    /** 当前有几个绑定客户端（MainActivity），用于判断服务是否在前台被使用。 */
    private int bindCount;

    /** 暂停/空闲超时后撤掉前台通知；重新播放时 ensureForeground 会再拉起来。 */
    private final Runnable idleDrop = new Runnable() {
        @Override
        public void run() {
            // 界面还开着（有绑定客户端）就留着通知；离开 App 且没在播才撤
            if (!playing && bindCount == 0) {
                dropForeground();
            }
        }
    };

    /** 耳机拔出：立刻暂停，避免声音从外放继续响。 */
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                if (playing || safeIsPlaying()) {
                    pauseInternal();
                }
            }
        }
    };

    // ---------------------------------------------------------------- 生命周期

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        speed = Store.loadSpeed(this);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createChannel();
        initPlayer();
        initSession();
        registerNoisyReceiver();
        // 立即进前台：Android 12+ 要求服务被 start 后调用 startForeground，
        // 即使还没有曲目，也先展示通知，保证锁屏/后台可用。
        ensureForeground();
        scheduleIdleDrop();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 立即进入前台并显示通知，避免被系统判定为后台
        ensureForeground();
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_TOGGLE.equals(action)) {
                toggle();
            } else if (ACTION_NEXT.equals(action)) {
                next();
            } else if (ACTION_PREV.equals(action)) {
                prev();
            } else if (ACTION_STOP.equals(action)) {
                pauseInternal();
            }
        }
        if (!playing) {
            scheduleIdleDrop();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        bindCount++;
        return binder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        bindCount = Math.max(0, bindCount - 1);
        if (bindCount == 0 && !playing) {
            // 界面关掉且没在播：重新计时，到点撤掉通知
            scheduleIdleDrop();
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        persistPositionNow();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        persistPositionNow();
        handler.removeCallbacksAndMessages(null);
        releaseFocus();
        unregisterNoisyReceiver();
        closeRemoteSource();
        if (player != null) {
            try {
                player.stop();
            } catch (Throwable ignored) {
            }
            player.release();
            player = null;
        }
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        if (inForeground) {
            dropForeground();
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- 初始化

    private void initPlayer() {
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);

        player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                prepared = true;
                durationMs = safeDuration();
                int start = pendingSeekMs;
                if (start > 0 && durationMs > 0 && start > durationMs - 1500) {
                    start = 0;
                }
                if (start > 0) {
                    try {
                        mp.seekTo(start);
                    } catch (Throwable ignored) {
                    }
                }
                updateMetadata();
                if (pendingAutoPlay) {
                    startPlayback();
                } else {
                    setState(PlaybackState.STATE_PAUSED, getPositionMs());
                    updateNotification();
                }
            }
        });

        player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                playing = false;
                if (index + 1 < playlist.size()) {
                    playIndex(index + 1, 0, true);
        } else {
                    // 最后一首播完：停在开头，等待用户再次播放
                    try {
                        mp.seekTo(0);
                    } catch (Throwable ignored) {
                    }
                    if (folderKey != null && !folderKey.isEmpty()) {
                        Store.saveFolderPosition(PlayerService.this, folderKey,
                                new Store.FolderPosition(
                                        current == null ? "" : current.uri, index, 0));
                    }
                    Store.savePosition(PlayerService.this, current == null ? "" : current.uri, index, 0);
                    releaseFocus();
                    setState(PlaybackState.STATE_STOPPED, 0);
                    updateNotification();
                    scheduleIdleDrop();
                }
            }
        });

        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                prepared = false;
                playing = false;
                String name = current == null ? "当前文件" : current.name;
                if (playlist.size() > 1 && index + 1 < playlist.size()) {
                    recordError("无法播放「" + name + "」，已跳过");
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            playIndex(index + 1, 0, true);
                        }
                    });
                } else {
                    recordError("无法播放「" + name + "」");
                    setState(PlaybackState.STATE_ERROR, 0);
                    updateNotification();
                    scheduleIdleDrop();
                }
                return true;
            }
        });
    }

    private void initSession() {
        session = new MediaSession(this, "LocalPlayerSession");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (playlist.isEmpty()) {
                    return;
                }
                if (!prepared) {
                    playIndex(index < 0 ? 0 : index, pendingSeekMs, true);
                } else {
                    startPlayback();
                }
            }

            @Override
            public void onPause() {
                pauseInternal();
            }

            @Override
            public void onSkipToNext() {
                next();
            }

            @Override
            public void onSkipToPrevious() {
                prev();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo((int) pos);
            }

            @Override
            public void onStop() {
                pauseInternal();
            }
        });
        session.setActive(true);
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    // ---------------------------------------------------------------- 对外接口

    public boolean hasPlaylist() {
        return !playlist.isEmpty();
    }

    /** 无论是否自动播放，都把服务拉到前台并显示通知（锁屏/后台必需）。 */
    public void startForegroundPlayback() {
        cancelIdleDrop();
        ensureForeground();
        if (current != null) {
            updateMetadata();
        }
    }

    public List<Track> getPlaylist() {
        return playlist;
    }

    public void setPlaylist(List<Track> list) {
        playlist.clear();
        if (list != null) {
            playlist.addAll(list);
        }
        if (current != null) {
            // 找不到就置 -1：否则 index 会停留在旧列表的下标上，
            // 界面高亮和 next()/prev() 都会算错
            index = -1;
            for (int i = 0; i < playlist.size(); i++) {
                if (playlist.get(i).uri.equals(current.uri)) {
                    index = i;
                    break;
                }
            }
        }
    }

    public void clearPlaylist() {
        playing = false;
        prepared = false;
        handler.removeCallbacks(ticker);
        closeRemoteSource();
        try {
            player.reset();
        } catch (Throwable ignored) {
        }
        playlist.clear();
        index = -1;
        current = null;
        durationMs = 0;
        pendingSeekMs = 0;
        wasPlayingBeforeFocusLoss = false;
        releaseFocus();
        cancelIdleDrop();
        dropForeground();
        if (session != null) {
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_NONE, 0, 1.0f).build());
            session.setMetadata(null);
        }
    }

    public Track getCurrentTrack() {
        return current;
    }

    public int getIndex() {
        return index;
    }

    public float getSpeed() {
        return speed;
    }

    public boolean isPlaying() {
        return playing && safeIsPlaying();
    }

    public boolean isPrepared() {
        return prepared;
    }

    public int getPositionMs() {
        if (prepared) {
            try {
                return Math.max(0, player.getCurrentPosition());
            } catch (Throwable t) {
                return 0;
            }
        }
        return Math.max(0, pendingSeekMs);
    }

    public int getDurationMs() {
        if (prepared) {
            int d = safeDuration();
            if (d > 0) {
                return d;
            }
        }
        return Math.max(0, durationMs);
    }

    /**
     * 切到指定曲目。startMs 为起始位置，autoPlay 为准备好后是否立即播放。
     */
    /** 保存某目录组合的播放记忆（由 MainActivity 按当前勾选目录计算 key）。 */
    public void setFolderKey(String key) {
        this.folderKey = key;
    }

    public void playIndex(int i, int startMs, boolean autoPlay) {
        if (i < 0 || i >= playlist.size()) {
            return;
        }
        index = i;
        current = playlist.get(i);
        prepared = false;
        playing = false;
        durationMs = 0;
        pendingSeekMs = Math.max(0, startMs);
        wasPlayingBeforeFocusLoss = false;
        pendingAutoPlay = autoPlay;
        handler.removeCallbacks(ticker);
        try {
            player.reset();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        } catch (Throwable t) {
            failCurrent(t);
            return;
        }
        if (autoPlay) {
            cancelIdleDrop();
            ensureForeground();
        }
        updateMetadata();
        setState(PlaybackState.STATE_BUFFERING, pendingSeekMs);
        updateNotification();
        openCurrent();
    }

    /**
     * 给当前曲目挂数据源并 prepare。
     * 远端（SMB/WebDAV）要建连接、取文件大小，都是网络 IO，必须放到后台线程，
     * 否则点一首歌就可能卡住主线程（NAS 掉线时直接 ANR）。
     */
    private void openCurrent() {
        final Track t = current;
        if (t == null) {
            return;
        }
        if (t.sourceType == Track.SRC_LOCAL) {
            try {
                player.setDataSource(getApplicationContext(), Uri.parse(t.uri));
                player.prepareAsync();
            } catch (Throwable e) {
                failCurrent(e);
            }
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                Object source;
                try {
                    Store.RemoteFolder rf = findRemoteByBase(t.sourceType, t.remoteBaseUrl);
                    String user = rf == null ? "" : rf.user;
                    String pass = rf == null ? "" : rf.pass;
                    if (t.sourceType == Track.SRC_SMB) {
                        source = new SmbMediaDataSource(t.uri, user, pass);
                    } else {
                        source = new WebDavMediaDataSource(t.uri, user, pass);
                    }
                } catch (final Throwable e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (current == t) {
                                failCurrent(e);
                            }
                        }
                    });
                    return;
                }
                final Object fSource = source;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (current != t) {
                            // 期间又切歌了：直接丢弃
                            closeSource(fSource);
                            return;
                        }
                        closeRemoteSource();
                        try {
                            player.setDataSource((android.media.MediaDataSource) fSource);
                            if (fSource instanceof SmbMediaDataSource) {
                                smbSource = (SmbMediaDataSource) fSource;
                            } else {
                                webdavSource = (WebDavMediaDataSource) fSource;
                            }
                            player.prepareAsync();
                        } catch (Throwable e) {
                            closeSource(fSource);
                            failCurrent(e);
                        }
                    }
                });
            }
        }, "open-remote").start();
    }

    /** 当前曲目打不开：提示用户并跳到下一首（没有下一首就停）。 */
    private void failCurrent(Throwable t) {
        Track cur = current;
        String name = cur == null ? "当前文件" : cur.name;
        recordError("无法打开「" + name + "」" + (t == null || t.getMessage() == null
                ? "" : "：" + t.getMessage()));
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (index + 1 < playlist.size()) {
                    playIndex(index + 1, 0, true);
                } else {
                    setState(PlaybackState.STATE_ERROR, 0);
                    updateNotification();
                    scheduleIdleDrop();
                }
            }
        }, 400);
    }

    private void closeSource(Object src) {
        if (src instanceof java.io.Closeable) {
            try {
                ((java.io.Closeable) src).close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void closeRemoteSource() {
        closeSource(smbSource);
        smbSource = null;
        closeSource(webdavSource);
        webdavSource = null;
    }

    /** 按 base 回查远端目录的账号密码（播放时需要）。 */
    private Store.RemoteFolder findRemoteByBase(int type, String base) {
        if (base == null) {
            return null;
        }
        for (Store.RemoteFolder f : Store.loadRemoteFolders(this)) {
            if (f.type == type && base.equals(f.base)) {
                return f;
            }
        }
        return null;
    }

    public void toggle() {
        if (playlist.isEmpty()) {
            return;
        }
        if (!prepared) {
            playIndex(index < 0 ? 0 : index, pendingSeekMs, true);
            return;
        }
        if (safeIsPlaying()) {
            pauseInternal();
        } else {
            startPlayback();
        }
    }

    public void next() {
        if (playlist.isEmpty()) {
            return;
        }
        int n = index < 0 ? 0 : (index + 1) % playlist.size();
        playIndex(n, 0, true);
    }

    public void prev() {
        if (playlist.isEmpty()) {
            return;
        }
        // 无论当前进度如何，都直接跳到上一首（不回当前曲开头）
        int p = index <= 0 ? playlist.size() - 1 : index - 1;
        playIndex(p, 0, true);
    }

    public void seekTo(int ms) {
        int target = Math.max(0, ms);
        if (!prepared) {
            pendingSeekMs = target;
            return;
        }
        int d = getDurationMs();
        if (d > 0 && target > d) {
            target = d;
        }
        try {
            player.seekTo(target);
        } catch (Throwable ignored) {
        }
        persistPositionNow();
        setState(safeIsPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, target);
    }

    /** 变速：0.5x ~ 2.0x，立即生效并持久化，下次启动沿用。 */
    public void setSpeed(float s) {
        if (s < 0.5f) {
            s = 0.5f;
        }
        if (s > 2.0f) {
            s = 2.0f;
        }
        speed = s;
        Store.saveSpeed(this, s);
        if (playing && prepared) {
            applySpeed();
            if (!safeIsPlaying()) {
                try {
                    player.start();
                } catch (Throwable ignored) {
                }
            }
            setState(PlaybackState.STATE_PLAYING, getPositionMs());
            updateNotification();
        }
    }

    // ---------------------------------------------------------------- 播放控制

    private void startPlayback() {
        if (!prepared) {
            return;
        }
        try {
            player.start();
        } catch (Throwable t) {
            return;
        }
        playing = true;
        cancelIdleDrop();
        applySpeed();
        requestFocus();
        ensureForeground();
        setState(PlaybackState.STATE_PLAYING, getPositionMs());
        updateNotification();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 30000L);
    }

    private void pauseInternal() {
        pauseInternal(false);
    }

    /**
     * @param keepResumeFlag true = 因音频焦点被抢（来电等）而暂停，拿到焦点后要自动续播。
     *                       之前这里无条件把 wasPlayingBeforeFocusLoss 清零，
     *                       导致"来电后自动恢复"这条功能实际从未生效。
     */
    private void pauseInternal(boolean keepResumeFlag) {
        boolean wasPlaying = playing || safeIsPlaying();
        if (prepared) {
            try {
                player.pause();
            } catch (Throwable ignored) {
            }
        }
        wasPlayingBeforeFocusLoss = keepResumeFlag && wasPlaying;
        playing = false;
        handler.removeCallbacks(ticker);
        persistPositionNow();
        if (!keepResumeFlag) {
            releaseFocus();
        }
        setState(PlaybackState.STATE_PAUSED, getPositionMs());
        updateNotification();
        scheduleIdleDrop();
    }

    private void applySpeed() {
        if (!prepared) {
            return;
        }
        try {
            PlaybackParams pp = new PlaybackParams();
            pp.setSpeed(speed);
            pp.setPitch(1.0f);
            player.setPlaybackParams(pp);
        } catch (Throwable ignored) {
        }
    }

    private boolean safeIsPlaying() {
        try {
            return player != null && prepared && player.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private int safeDuration() {
        try {
            int d = player.getDuration();
            return d > 0 ? d : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 30 秒保存一次播放进度（MediaPlayer 内部已自带 partial wake lock，无需 1Hz 轮询唤醒）。 */
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!playing) {
                return;
            }
            persistPositionNow();
            handler.postDelayed(this, 30000L);
        }
    };

    private void persistPositionNow() {
        if (current == null) {
            return;
        }
        if (folderKey != null && !folderKey.isEmpty()) {
            Store.saveFolderPosition(this, folderKey,
                    new Store.FolderPosition(current.uri, index, getPositionMs()));
        }
        Store.savePosition(this, current.uri, index, getPositionMs());
    }

    // ---------------------------------------------------------------- 音频焦点

    private void requestFocus() {
        if (audioManager == null) {
            return;
        }
        if (focusRequest == null) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                        @Override
                        public void onAudioFocusChange(int change) {
                            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                                // 永久丢失焦点：记住进度但不自动续播
                                focusLossPositionMs = prepared ? getPositionMs() : 0;
                                pauseInternal(false);
                            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                // 来电、语音助手等短暂抢占：记住"之前是否在播"，挂断后自动恢复
                                focusLossPositionMs = prepared ? getPositionMs() : 0;
                                pauseInternal(true);
                            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                                // 可降音量场景（如导航播报）：压低音量而非暂停
                                try {
                                    player.setVolume(0.25f, 0.25f);
                                } catch (Throwable ignored) {
                                }
                            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                                try {
                                    player.setVolume(1.0f, 1.0f);
                                } catch (Throwable ignored) {
                                }
                                // 焦点回归（如电话挂断）：此前正在播则自动续播，否则保持暂停
                                if (wasPlayingBeforeFocusLoss) {
                                    wasPlayingBeforeFocusLoss = false;
                                    resumeAfterFocusLoss();
                                }
                            }
                        }
                    })
                    .build();
        }
        try {
            audioManager.requestAudioFocus(focusRequest);
        } catch (Throwable ignored) {
        }
    }

    private void releaseFocus() {
        if (audioManager != null && focusRequest != null) {
            try {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 焦点回归后的自动续播：从来电前进度继续。 */
    private void resumeAfterFocusLoss() {
        try {
            if (!prepared && playlist.size() > 0) {
                // 期间被回收过：重新准备并自动播放
                playIndex(index < 0 ? 0 : index, (int) focusLossPositionMs, true);
            } else if (!safeIsPlaying()) {
                startPlayback();
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            player.seekTo((int) focusLossPositionMs);
                        } catch (Throwable ignored) {
                        }
                    }
                }, 220);
            }
        } catch (Throwable ignored) {
        }
    }

    // MediaPlayer 内部已为解码器持有 partial wake lock，应用层无需额外 acquire，
    // 避免锁屏下重复持锁导致功耗叠加。
    // （原 acquireWakeLock/releaseWakeLock 两个空方法已删除）

    // ---------------------------------------------------------------- 系统事件

    private void registerNoisyReceiver() {
        try {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(noisyReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(noisyReceiver, f);
            }
        } catch (Throwable ignored) {
        }
    }

    private void unregisterNoisyReceiver() {
        try {
            unregisterReceiver(noisyReceiver);
        } catch (Throwable ignored) {
        }
    }

    /** 记录一条待提示的错误，由界面取走并 toast。 */
    private void recordError(String msg) {
        pendingError = msg;
    }

    /** 取走并清空待提示的错误；没有则返回 null。 */
    public String consumeError() {
        String e = pendingError;
        pendingError = null;
        return e;
    }

    // ---------------------------------------------------------------- 前台通知

    /** 重新开始播放时取消"空闲撤通知"计时。 */
    private void cancelIdleDrop() {
        handler.removeCallbacks(idleDrop);
    }

    private void scheduleIdleDrop() {
        handler.removeCallbacks(idleDrop);
        handler.postDelayed(idleDrop, IDLE_DROP_FOREGROUND_MS);
    }

    /**
     * 撤掉前台通知（服务本身继续活着，仍可被绑定）。
     * 下次播放时 ensureForeground 会重新 startForeground。
     */
    private void dropForeground() {
        if (!inForeground) {
            return;
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        inForeground = false;
    }

    // ---------------------------------------------------------------- 通知 / 锁屏

    private void setState(int state, long position) {
        if (session == null) {
            return;
        }
        PlaybackState.Builder b = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY
                        | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_STOP
                        | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS);
        b.setState(state, Math.max(0, position), Math.max(0.1f, speed));
        try {
            session.setPlaybackState(b.build());
        } catch (Throwable ignored) {
        }
    }

    private void updateMetadata() {
        if (session == null || current == null) {
            return;
        }
        ensureArtwork();
        MediaMetadata.Builder mb = new MediaMetadata.Builder();
        mb.putString(MediaMetadata.METADATA_KEY_TITLE, current.name);
        mb.putString(MediaMetadata.METADATA_KEY_ARTIST,
                current.folder.isEmpty() ? "本地音频" : current.folder);
        mb.putString(MediaMetadata.METADATA_KEY_ALBUM, "本地音频播放器");
        mb.putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, getDurationMs()));
        if (artworkSmall != null) {
            mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artworkSmall);
            mb.putBitmap(MediaMetadata.METADATA_KEY_ART, artworkSmall);
        }
        try {
            session.setMetadata(mb.build());
        } catch (Throwable ignored) {
        }
    }

    /** 曲目切换时取封面：命中缓存立即用，否则后台解析后补发通知。 */
    private void ensureArtwork() {
        final Track t = current;
        if (t == null) {
            artwork = null;
            artworkSmall = null;
            artworkUri = "";
            return;
        }
        if (t.uri.equals(artworkUri)) {
            return;
        }
        artworkUri = t.uri;
        // 先把上一首的封面清掉：异步加载期间通知/锁屏不该继续显示旧封面
        artwork = Artwork.cached(t.uri);
        artworkSmall = small(artwork);
        if (artwork != null) {
            return;
        }
        final String want = t.uri;
        Artwork.loadAsync(this, want, new Artwork.Cb() {
            @Override
            public void onArt(Bitmap bmp) {
                if (current != null && want.equals(current.uri)) {
                    artwork = bmp;
                    artworkSmall = small(bmp);
                    updateMetadata();
                    updateNotification();
                }
            }
        });
    }

    /** 当前封面（供界面复用，可能为 null）。 */
    public Bitmap getArtwork() {
        return artwork;
    }

    private static Bitmap small(Bitmap b) {
        if (b == null) {
            return null;
        }
        final int max = Math.max(b.getWidth(), b.getHeight());
        if (max <= 320) {
            return b;
        }
        try {
            final float f = 320f / max;
            return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * f)),
                    Math.max(1, Math.round(b.getHeight() * f)), true);
        } catch (Throwable t) {
            return b;
        }
    }

    private PendingIntent serviceIntent(String action, int code) {
        Intent i = new Intent(this, PlayerService.class);
        i.setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean isPlaying = isPlaying();
        String title = current == null ? "本地音频播放器" : current.name;
        String sub;
        if (current == null) {
            sub = "点击选择目录开始播放";
        } else {
            sub = (current.folder.isEmpty() ? "本地音频" : current.folder)
                    + " · " + fmt(speed) + " 倍速";
        }

        Notification.Action aPrev = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_prev), "上一首",
                serviceIntent(ACTION_PREV, 11)).build();
        Notification.Action aToggle = new Notification.Action.Builder(
                Icon.createWithResource(this, isPlaying ? R.drawable.ic_pause : R.drawable.ic_play),
                isPlaying ? "暂停" : "播放", serviceIntent(ACTION_TOGGLE, 12)).build();
        Notification.Action aNext = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_next), "下一首",
                serviceIntent(ACTION_NEXT, 13)).build();

        // 速度调整：打开播放界面并自动弹出速度选择
        Intent speedOpen = new Intent(this, MainActivity.class);
        speedOpen.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        speedOpen.putExtra(EXTRA_SHOW_SPEED, true);
        PendingIntent speedPending = PendingIntent.getActivity(this, 14, speedOpen,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action aSpeed = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_speed), "倍速",
                speedPending).build();

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(sub)
                .setContentIntent(contentIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(isPlaying)
                .addAction(aPrev)
                .addAction(aToggle)
                .addAction(aNext)
                .addAction(aSpeed);
        if (artworkSmall != null) {
            b.setLargeIcon(artworkSmall);
        }
        if (session != null) {
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return b.build();
    }

    private void ensureForeground() {
        Notification n = buildNotification();
        if (!inForeground) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIF_ID, n);
                }
                inForeground = true;
            } catch (Throwable t) {
                // Android 12+ 后台启动前台服务会被拒（ForegroundServiceStartNotAllowedException）。
                // 退回普通通知，至少让通知栏/锁屏控件还能用，不要崩。
                try {
                    notifManager().notify(NOTIF_ID, n);
                } catch (Throwable ignored) {
                }
            }
        } else {
            notifManager().notify(NOTIF_ID, n);
        }
    }

    private void updateNotification() {
        if (!inForeground) {
            return;
        }
        try {
            notifManager().notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private NotificationManager notifManager() {
        return (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static String fmt(float s) {
        return String.format(java.util.Locale.US, "%.1f", s);
    }
}