package com.tingjiang.app.player;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.KeyEvent;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {

    private static final int REQ_TREE = 100;
    private static final int REQ_NOTIF = 101;
    private static final float[] SPEEDS = {0.5f, 1.0f, 1.5f, 2.0f};

    private static final int[] SORTS = {
            Store.SORT_NAME_ASC,
            Store.SORT_NAME_DESC,
            Store.SORT_DATE_NEW,
            Store.SORT_DATE_OLD,
            Store.SORT_PATH,
            Store.SORT_LENGTH,
            Store.SORT_CUSTOM
    };

    private PlayerService service;
    private boolean bound;
    private boolean restoredOnce;
    private boolean scanning;
    /** 扫描进行中又被要求重扫：等当前这轮结束再补一次。 */
    private boolean pendingReload;

    private final ArrayList<Track> tracks = new ArrayList<Track>();
    private TrackAdapter adapter;
    private ListView list;
    private TextView timePos;
    private TextView timeDur;
    private int lastTimePad1 = -1;
    private int lastTimePad2 = -1;
    private TextView trackCount;
    private TextView btnSort;
    private final Runnable sortLabelTimer = new Runnable() {
        @Override
        public void run() {
            if (btnSort != null && !sortPopupVisible()) {
                btnSort.setText("排序");
            }
        }
    };

    private boolean sortPopupVisible() {
        return sortPopup != null && sortPopup.isShowing();
    }
    private TextView btnFolders;
    private TextView btnPick;
    private SeekBar seek;
    private ImageButton btnPlay;
    private TextView btnSpeed;
    /** 底栏时间下方、播放键上方的当前文件名（点击跳到列表对应行）。 */
    private TextView nowTitle;

    /** 主题：Store.THEME_FOLLOW_SYSTEM / THEME_LIGHT / THEME_DARK */
    private int themeMode = Store.THEME_FOLLOW_SYSTEM;
    private ImageView btnThemeIcon;
    private TextView btnThemeA;
    private View btnTheme;
    private ImageView btnSearch;
    private EditText searchInput;
    private boolean searchExpanded;
    /** 当前生效的搜索过滤词（小写），空串 = 不过滤 */
    private String searchFilter = "";
    private FastScroller fastScroller;
    private long lastTrackCountClickTime = 0;

    // 配色板（由 isDark 计算，所有动态构建的视图统一取这里的颜色）
    private int cBg;
    private int cCard;
    private int cPopup;
    private int cText1;
    private int cText2;
    private int cAccent;
    private int cAccentSoft;
    private int cAccentText;
    private int cPill;
    private int cDivider;

    private int currentSort;
    /** true = 所有已选目录的文件混合排序；false = 各目录内部排序后按目录顺序拼接。 */
    private boolean mixedSort = true;
    /** 曲目 uri -> 所属已选目录下标（目录列表顺序），用于分组排序。 */
    private final HashMap<String, Integer> uriGroup = new HashMap<String, Integer>();
    private boolean isDark = true;
    private PopupWindow speedPopup;
    private PopupWindow sortPopup;
    private PopupWindow trackPopup;
    private PopupWindow foldersPopup;
    private FrameLayout dragLayer;
    private ImageView dragFloat;
    private int dragOrigIndex = -1;
    private int dragTargetIndex = -1;
    private float dragDownRawY;
    private int dragRowHeight;
    private int dragScrollAccum;
    private boolean dragHandleVisible = true;
    private boolean userSeeking;
    private int highlighted = -2;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            ui.postDelayed(this, 500);
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((PlayerService.LocalBinder) binder).getService();
            restoreAndLoad();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            // 进程被杀时回调；连接仍然注册着，bound 保持 true，等 onStop 再解绑
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        themeMode = Store.loadTheme(this);
        isDark = Store.isDark(this, themeMode);
        computePalette();
        // 先铺窗口底色，避免从深色主题切换过来时闪一下
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(cBg));
        getWindow().setStatusBarColor(cBg);
        setTheme(R.style.AppTheme_Dark);
        setContentView(R.layout.activity_main);
        installCrashLogger();

        dragLayer = (FrameLayout) findViewById(R.id.root_layer);
        list = (ListView) findViewById(R.id.list);
        timePos = (TextView) findViewById(R.id.time_pos);
        timeDur = (TextView) findViewById(R.id.time_dur);
        btnTheme = findViewById(R.id.btn_theme);
        btnThemeIcon = (ImageView) btnTheme.findViewById(R.id.btn_theme_icon);
        btnThemeA = (TextView) btnTheme.findViewById(R.id.btn_theme_a);
        btnSearch = (ImageView) findViewById(R.id.btn_search);
        searchInput = (EditText) findViewById(R.id.search_input);
        trackCount = (TextView) findViewById(R.id.track_count);
        trackCount.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long now = System.currentTimeMillis();
                if (now - lastTrackCountClickTime < 320) {
                    lastTrackCountClickTime = 0;
                    if (!tracks.isEmpty()) {
                        list.setSelectionFromTop(0, dp(8));
                    }
                } else {
                    lastTrackCountClickTime = now;
                }
            }
        });
        trackCount.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (!tracks.isEmpty()) {
                    list.setSelectionFromTop(0, dp(8));
                }
                return true;
            }
        });
        if (btnTheme != null) {
            btnThemeIcon.setImageResource(themeIconRes());
            btnTheme.setContentDescription(themeButtonLabel());
            btnTheme.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // 自动 → 明亮 → 黑暗 → 自动
                    themeMode = themeMode == Store.THEME_FOLLOW_SYSTEM
                            ? Store.THEME_LIGHT
                            : (themeMode == Store.THEME_LIGHT
                                    ? Store.THEME_DARK : Store.THEME_FOLLOW_SYSTEM);
                    Store.saveTheme(MainActivity.this, themeMode);
                    recreate();
                }
            });
        }
        btnSort = (TextView) findViewById(R.id.btn_sort);
        btnFolders = (TextView) findViewById(R.id.btn_folders);
        btnPick = (TextView) findViewById(R.id.btn_pick);
        seek = (SeekBar) findViewById(R.id.seek);
        btnPlay = (ImageButton) findViewById(R.id.btn_play);
        btnSpeed = (TextView) findViewById(R.id.btn_speed);
        nowTitle = (TextView) findViewById(R.id.now_title);
        if (nowTitle != null) {
            // 单击无功能；双击或长按 → 跳到当前播放行的列表位置
            nowTitle.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    long now = System.currentTimeMillis();
                    if (now - lastTitleClickTime < 320) {
                        lastTitleClickTime = 0;
                        jumpToNowPlaying();
                    } else {
                        lastTitleClickTime = now;
                    }
                }
            });
            nowTitle.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    jumpToNowPlaying();
                    return true;
                }
            });
        }

        currentSort = Store.loadSort(this);
        mixedSort = Store.loadMixedSort(this);
        btnSort.setText("排序");

        adapter = new TrackAdapter();
        list.setAdapter(adapter);
        list.setEmptyView(findViewById(R.id.empty_view));
        fastScroller = (FastScroller) findViewById(R.id.fast_scroller);
        if (fastScroller != null) {
            fastScroller.setList(list);
        }
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (service == null || position < 0 || position >= tracks.size()) {
                    return;
                }
                // 用 uri 在播放队列里定位：搜索过滤时可见列表下标 ≠ 播放队列下标
                int queueIndex = queueIndexOf(tracks.get(position).uri);
                if (queueIndex >= 0) {
                    service.playIndex(queueIndex, 0, true);
                }
            }
        });
        // 长按文件名：排除 / 重命名 / 拖动自定义排序
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view,
                                           int position, long id) {
                if (position >= 0 && position < tracks.size()) {
                    showTrackMenu(view, position);
                }
                return true;
            }
        });

        findViewById(R.id.btn_pick).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddSourcePopup();
            }
        });

        btnFolders.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (v == btnFolders) {
                    showFoldersPopup(v);
                }
            }
        });

        btnSort.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSortPopup(v);
            }
        });

        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service != null) {
                    service.toggle();
                }
            }
        });
        findViewById(R.id.btn_prev).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service != null) {
                    service.prev();
                }
            }
        });
        findViewById(R.id.btn_next).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (service != null) {
                    service.next();
                }
            }
        });
        btnSpeed.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSpeedPopup(v);
            }
        });

        setupSearch();

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && service != null) {
                    int d = service.getDurationMs();
                    timePos.setText(formatTime((int) (d * (progress / 1000.0))));
                    alignTimeColons();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                userSeeking = false;
                if (service != null) {
                    int d = service.getDurationMs();
                    service.seekTo((int) (d * (bar.getProgress() / 1000.0)));
                }
            }
        });

        btnSpeed.setText(formatSpeed(Store.loadSpeed(this)));

        // 「目录」按钮：显示已添加的目录标签 + 向下箭头
        btnFolders.setText(folderLabel());
        applyFolderButtonArrow();

        applyThemeColors();
        askNotificationPermission();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                maybeShowCrashLog();
            }
        }, 600);

        // 若来自通知"倍速"按钮：自动弹出速度选择
        if (getIntent() != null && getIntent().getBooleanExtra(
                PlayerService.EXTRA_SHOW_SPEED, false)) {
            getIntent().removeExtra(PlayerService.EXTRA_SHOW_SPEED);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showSpeedPopup(btnSpeed);
                }
            }, 200);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(PlayerService.EXTRA_SHOW_SPEED, false)) {
            intent.removeExtra(PlayerService.EXTRA_SHOW_SPEED);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showSpeedPopup(btnSpeed);
                }
            }, 150);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 关键：服务必须被 start（而不只是 bind），Android 12+ 才允许 startForeground。
        // startService + bindService 组合：start 让服务进前台并保活，bind 提供调用接口。
        Intent i = new Intent(this, PlayerService.class);
        startService(i);
        if (!bound) {
            bindService(i, conn, Context.BIND_AUTO_CREATE);
            // 立即置位：绑定是异步的，若在 onServiceConnected 之前就 onStop，
            // 这里必须已经记为 true，否则会漏掉 unbindService 造成 ServiceConnection 泄漏。
            bound = true;
        }
        ui.post(refresher);
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(refresher);
        dismissAllPopups();
        if (searchExpanded) {
            searchExpanded = false;
            if (searchInput != null) {
                hideSoftInput(searchInput);
                searchInput.setText("");
                searchInput.setTranslationX(0f);
                searchInput.setAlpha(1f);
                searchInput.setVisibility(View.GONE);
            }
            searchFilter = "";
            restoreFullTracks();
        }
        if (bound) {
            try {
                unbindService(conn);
            } catch (Throwable ignored) {
            }
            bound = false;
            service = null;
        }
        // 不停掉服务：让它继续在后台前台化播放（锁屏/切后台时通知可控制）。
        // 用户从任务管理器划掉 App 时，onTaskRemoved 会持久化进度。
        super.onStop();
    }

    // ---------------------------------------------------------------- 配色

    /** 三档按钮上的文字：自动 / 明亮 / 黑暗。 */
    private int themeIconRes() {
        switch (themeMode) {
            case Store.THEME_LIGHT:
                return R.drawable.ic_theme_light;
            case Store.THEME_DARK:
                return R.drawable.ic_theme_dark;
            default:
                return R.drawable.ic_theme_auto;
        }
    }

    private String themeButtonLabel() {
        switch (themeMode) {
            case Store.THEME_LIGHT:
                return "日间模式";
            case Store.THEME_DARK:
                return "夜间模式";
            default:
                return "自动模式";
        }
    }

    /** 按 isDark 计算一整套颜色，供布局着色与各弹层复用。 */
    private void computePalette() {
        if (isDark) {
            cBg = 0xFF1A1A1C;
            cCard = 0xFF2C2C2E;
            cPopup = 0xFF1C1C1E;
            cText1 = 0xFFF2F2F7;
            cText2 = 0xFF8E8E93;
            cAccent = 0xFF9E9BFF;
            cAccentSoft = 0x339E9BFF;
            cAccentText = 0xFFB9B7FF;
            cPill = 0x1FFFFFFF;
            cDivider = 0x1FFFFFFF;
        } else {
            // 浅色刻意压暗一档：底色用灰调，卡片不用纯白，避免刺眼
            cBg = 0xFFE4E4E9;
            cCard = 0xFFF4F4F7;
            cPopup = 0xFFF7F7FA;
            cText1 = 0xFF1B1B20;
            cText2 = 0xFF65656C;
            cAccent = 0xFF5E5CE6;
            cAccentSoft = 0x1A5E5CE6;
            cAccentText = 0xFF4B49D6;
            cPill = 0x10000000;
            cDivider = 0x24000000;
        }
    }

    private void applyThemeColors() {
        int accent = cAccent;
        int text1 = cText1;
        int text2 = cText2;
        int bg = cBg;
        int card = cCard;
        int pill = cPill;

        // 窗口底色 / 状态栏：跟随明暗，避免切换时闪一下旧底色
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(bg));
        getWindow().setStatusBarColor(bg);
        int vis = getWindow().getDecorView().getSystemUiVisibility();
        if (!isDark) {
            vis |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        } else {
            vis &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);

        ViewGroup root = (ViewGroup) findViewById(android.R.id.content);
        View content = root.getChildAt(0);
        content.setBackgroundColor(bg);

        // 卡片：顶栏 / 列表 / 悬浮底栏（圆角）
        applyGlass(findViewById(R.id.card_top), card, 18f);
        View listCard = (View) list.getParent();
        applyGlass(listCard, card, 18f);
        applyGlass(findViewById(R.id.player_card), card, 18f);
        // 按圆角轮廓裁剪子视图：列表项高亮滚到首/末行时，直角边会被卡片圆角切掉。
        // 注意：容器必须有自己的背景（非空 outline），否则 clipToOutline 会把子视图整个裁掉。
        listCard.setClipToOutline(true);
        // 半透明胶囊：目录组（占满剩余宽度，向右延伸到明暗按钮原位置）/ 排序组 / 速度
        applyPill(findViewById(R.id.pill_folders), pill, 19f);
        applyPill(findViewById(R.id.pill_sort), pill, 19f);
        applyPill(btnSpeed, pill, 19f);
        // 圆形按钮（查找 / 明暗）：明暗已移到列表卡片右上角悬浮，圆形底圆角 18dp 匹配 28dp
        applyPill(btnSearch, pill, 18f);
        // 明暗按钮去掉外框/底色，只保留右上角图案
        btnTheme.setBackground(null);
        int iconColor = cText1;
        btnThemeIcon.setColorFilter(iconColor);
        int aColor = isDark ? 0xFF1B1B20 : 0xFFF4F4F7;
        boolean showA = themeMode == Store.THEME_FOLLOW_SYSTEM;
        btnThemeA.setVisibility(showA ? View.VISIBLE : View.GONE);
        if (btnThemeA.getVisibility() == View.VISIBLE) {
            btnThemeA.setTextColor(aColor);
        }
        if (btnSearch != null) {
            btnSearch.setColorFilter(cText1);
        }
        applySearchInputBg();

        View dividerPick = findViewById(R.id.divider_pick);
        if (dividerPick != null) {
            dividerPick.setBackgroundColor(cDivider);
        }
        // 列表分隔线：深色用半透明白，浅色用淡灰
        list.setDivider(new android.graphics.drawable.ColorDrawable(cDivider));
        list.setDividerHeight(Math.max(1, Math.round(0.5f
                * getResources().getDisplayMetrics().density)));

        trackCount.setTextColor(text2);
        timePos.setTextColor(text2);
        timeDur.setTextColor(text2);
        // 总时长加圆角浅灰底，与已播放时长区分
        applyPill(timeDur, isDark ? 0x2EFFFFFF : 0x1F8E8E93, 6f);
        if (nowTitle != null) {
            nowTitle.setTextColor(service != null && service.getCurrentTrack() != null
                    ? text1 : text2);
        }

        View emptyView = findViewById(R.id.empty_view);
        if (emptyView instanceof TextView) {
            ((TextView) emptyView).setTextColor(text2);
        }

        // 进度条：轨道底色/进度/拇指都跟随主题
        try {
            android.content.res.ColorStateList cs =
                    android.content.res.ColorStateList.valueOf(accent);
            seek.setProgressTintList(cs);
            seek.setThumbTintList(cs);
            seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(
                    isDark ? 0x29FFFFFF : 0x1F000000));
        } catch (Throwable ignored) {
        }

        // 播放/暂停键：Apple Music 风格半透明圆底（由 drawable 提供，跟随主题）
        btnPlay.setColorFilter(text1);
        // 上一首/下一首：Apple Music 风格，图标跟随主文字色
        ((ImageButton) findViewById(R.id.btn_prev)).setColorFilter(text1);
        ((ImageButton) findViewById(R.id.btn_next)).setColorFilter(text1);
        // 速度/排序/选目录/主题：强调色
        btnSpeed.setTextColor(accent);
        btnSort.setTextColor(accent);
        btnPick.setTextColor(accent);
        btnFolders.setTextColor(accent);
        // btnThemeIcon 图标色已在上面 setColorFilter 处理
        if (fastScroller != null) {
            fastScroller.setDark(isDark);
        }
    }

    private void applyGlass(View v, int color, float cornerDp) {
        if (v == null) return;
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(Math.round(cornerDp * getResources().getDisplayMetrics().density));
        g.setColor(color);
        v.setBackground(g);
    }

    /** 给 Dialog 的自定义内容套当前主题：卡片底色 + 主/次文字 + 列表内控件。 */
    private void themeDialogCard(Dialog d) {
        try {
            ViewGroup content = (ViewGroup) d.findViewById(android.R.id.content);
            if (content == null || content.getChildCount() == 0) {
                return;
            }
            View card = content.getChildAt(0);
            applyGlass(card, cCard, 18f);
            retintTexts(card);
        } catch (Throwable ignored) {
        }
    }

    /** 把深色配色写死的文字色替换成当前主题的对应色。 */
    private void retintTexts(View v) {
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            int col = tv.getCurrentTextColor();
            if (col == 0xFFF2F2F7) {
                tv.setTextColor(cText1);
            } else if (col == 0xFF8E8E93 || col == 0xFF98989F) {
                tv.setTextColor(cText2);
            } else if (col == 0xFF9E9BFF || col == 0xFFB9B7FF || col == 0xFF6C6AEF) {
                tv.setTextColor(cAccent);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                retintTexts(g.getChildAt(i));
            }
        }
    }

    private void applyPill(View v, int color, float cornerDp) {
        if (v == null) return;
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(Math.round(cornerDp * getResources().getDisplayMetrics().density));
        g.setColor(color);
        v.setBackground(g);
    }

    // ---------------------------------------------------------------- 搜索
    /** 搜索框：点击放大镜在主题按钮左侧向左展开，模糊过滤当前目录文件名。 */
    private void setupSearch() {
        if (searchInput == null || btnSearch == null) {
            return;
        }
        // 默认收起：不占位、不拦截点击
        searchInput.setVisibility(View.GONE);
        searchExpanded = false;

        // 背景：圆角胶囊（颜色随主题在 applyThemeColors 里重设）
        applySearchInputBg();

        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSearch();
            }
        });

        // 输入即过滤（防抖 150ms，避免每次击键都全量重排）
        final Handler debouncer = new Handler(Looper.getMainLooper());
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                applySearchFilter();
            }
        };
        searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                debouncer.removeCallbacks(apply);
                debouncer.postDelayed(apply, 150);
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });

        // 回车/返回键：收起搜索框（向右收回，回到搜索图标状态）
        searchInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent e) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    hideSoftInput(v);
                    return true;
                }
                return false;
            }
        });
        searchInput.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK
                        && event.getAction() == KeyEvent.ACTION_UP
                        && searchExpanded) {
                    closeSearch();
                    return true;
                }
                return false;
            }
        });
    }

    private void toggleSearch() {
        if (!searchExpanded) {
            openSearch();
        } else {
            closeSearch();
        }
    }

    /** 展开：搜索框从查找按钮位置向右滑出，覆盖顶栏按钮，聚焦并弹键盘。 */
    private void openSearch() {
        searchExpanded = true;
        searchInput.setVisibility(View.VISIBLE);
        searchInput.animate().cancel();
        searchInput.setAlpha(0f);
        searchInput.setTranslationX(-dp(36));
        searchInput.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(180)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.2f))
                .start();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                searchInput.requestFocus();
                showSoftInput(searchInput);
            }
        }, 180);
        // 若已有输入词，立即生效
        String q = textOf(searchInput);
        if (!q.isEmpty()) {
            searchFilter = q.toLowerCase(Locale.US);
        }
        applySearchFilter();
    }

    /** 收起：滑出淡出，清空过滤，恢复顶栏按钮。 */
    private void closeSearch() {
        searchExpanded = false;
        hideSoftInput(searchInput);
        searchInput.animate().cancel();
        searchInput.animate()
                .alpha(0f)
                .translationX(-dp(36))
                .setDuration(160)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (!searchExpanded) {
                            searchInput.setText("");
                            searchInput.setTranslationX(0f);
                            searchInput.setAlpha(1f);
                            searchInput.setVisibility(View.GONE);
                        }
                    }
                })
                .start();
        searchFilter = "";
        applySearchFilter();
        updateStatus();
    }

    private void applySearchInputBg() {
        if (searchInput == null) {
            return;
        }
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(10));
        // 不透明底：用卡片色（与顶栏一致）盖住下方按钮
        bg.setColor(isDark ? 0xFF1C1C1E : 0xFFF4F4F7);
        searchInput.setBackground(bg);
        searchInput.setTextColor(cText1);
        searchInput.setHintTextColor(cText2);
    }

    /** 模糊匹配：query 每个字符须按出现顺序包含在 name 中（大小写不敏感）。 */
    private boolean fuzzyMatch(String query, String name) {
        String q = query.toLowerCase(Locale.US);
        String n = name.toLowerCase(Locale.US);
        int qi = 0;
        for (int ni = 0; ni < n.length() && qi < q.length(); ni++) {
            if (n.charAt(ni) == q.charAt(qi)) {
                qi++;
            }
        }
        return qi == q.length();
    }

    /** 匹配文件名或所在文件夹，返回是否命中。 */
    private boolean fuzzyMatchAny(String query, Track t) {
        if (fuzzyMatch(query, t.name)) {
            return true;
        }
        if (t.folder != null && !t.folder.isEmpty() && fuzzyMatch(query, t.folder)) {
            return true;
        }
        return false;
    }

    private void applySearchFilter() {
        String q = textOf(searchInput);
        String filter = q.trim().toLowerCase(Locale.US);
        if (filter.equals(searchFilter) && !filter.isEmpty()) {
            return;
        }
        searchFilter = filter;
        if (filter.isEmpty()) {
            restoreFullTracks();
            updateStatus();
            return;
        }
        applyFilteredList(filter);
    }

    /** 保存全量 tracks 的引用，过滤时从全量里挑子集，清空时直接复原。 */
    private final ArrayList<Track> allTracks = new ArrayList<Track>();

    private void applyFilteredList(String filter) {
        ArrayList<Track> filtered = new ArrayList<Track>();
        for (Track t : allTracks) {
            if (t != null && t.name != null && fuzzyMatchAny(filter, t)) {
                filtered.add(t);
            }
        }
        tracks.clear();
        tracks.addAll(filtered);
        adapter.notifyDataSetChanged();
        // 列表为空时 ListView 会显示 empty_view：搜索无匹配时改提示，不要误报「还没有选择目录」
        if (filtered.isEmpty()) {
            setSearchEmptyHint(filter);
        } else {
            restoreEmptyHint();
            // 搜索结果：自动跳到第一个文件位置
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!tracks.isEmpty()) {
                        list.setSelectionFromTop(0, dp(8));
                    }
                }
            });
        }
        updateStatus();
    }

    private void setSearchEmptyHint(String filter) {
        View ev = findViewById(R.id.empty_view);
        if (ev instanceof TextView) {
            ((TextView) ev).setText("无匹配结果\n没有找到包含「" + filter + "」的文件");
        }
    }

    private void restoreEmptyHint() {
        View ev = findViewById(R.id.empty_view);
        if (ev instanceof TextView) {
            ((TextView) ev).setText(R.string.empty_hint);
        }
    }

    private void restoreFullTracks() {
        tracks.clear();
        tracks.addAll(allTracks);
        restoreEmptyHint();
        adapter.notifyDataSetChanged();
        updateStatus();
    }

    private String textOf(EditText et) {
        return et == null ? "" : et.getText().toString();
    }

    private void showSoftInput(View v) {
        try {
            v.setFocusable(true);
            v.setFocusableInTouchMode(true);
            v.requestFocus();
            v.post(new Runnable() {
                @Override
                public void run() {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager)
                                    getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void hideSoftInput(View v) {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 弹层
    private void dismissAllPopups() {
        if (speedPopup != null && speedPopup.isShowing()) {
            speedPopup.dismiss();
            speedPopup = null;
        }
        if (sortPopup != null && sortPopup.isShowing()) {
            sortPopup.dismiss();
            sortPopup = null;
        }
        if (trackPopup != null && trackPopup.isShowing()) {
            trackPopup.dismiss();
            trackPopup = null;
        }
        if (foldersPopup != null && foldersPopup.isShowing()) {
            foldersPopup.dismiss();
            foldersPopup = null;
        }
    }

    /**
     * 通用弹层：宽度由 widthDp 控制（dp），0 表示与 anchor 一致；
     * 水平居中对齐 anchor 中心，垂直按 openBelow/center 决定。
     */
    private PopupWindow buildListPopup(View anchor, View popupView, int[] ids,
                                        String[] labels, int checked,
                                        boolean openBelow, boolean center,
                                        int widthDp,
                                        Runnable onPicked) {
        final View popupRoot = popupView;
        final int screenW = getResources().getDisplayMetrics().widthPixels;

        // 各选项文字所需宽度（含每行左右 padding），保证整行显示完整、不出现…
        int textW = 0;
        int padW = 0;
        for (int i = 0; i < ids.length; i++) {
            TextView tv0 = (TextView) popupView.findViewById(ids[i]);
            tv0.setText(labels[i]);
            float tw = tv0.getPaint().measureText(labels[i]);
            if (tw > textW) {
                textW = (int) Math.ceil(tw);
            }
            padW = Math.max(padW, tv0.getPaddingLeft() + tv0.getPaddingRight());
        }
        int contentW = textW + padW + dp(16); // + 卡片内边距余量

        // 宽度：widthDp>0 用指定 dp，否则取「anchor 宽 / 内容自然宽」中较大者
        final int popW;
        if (widthDp > 0) {
            popW = Math.round(widthDp * getResources().getDisplayMetrics().density);
        } else {
            int anchorW = anchor.getWidth() > 0 ? anchor.getWidth()
                    : Math.round(240 * getResources().getDisplayMetrics().density);
            int w = Math.max(anchorW, contentW);
            // 不超过屏幕（留 16dp 边距）
            int maxW = screenW - dp(16);
            if (w > maxW) {
                w = maxW;
            }
            popW = w;
        }
        final PopupWindow pop = new PopupWindow(popupView, popW,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pop.setOutsideTouchable(true);
        pop.setFocusable(true);

        final int accent = cAccent;
        final int normal = cText2;
        final int accentSoft = cAccentSoft;
        final int radius = Math.round(10 * getResources().getDisplayMetrics().density);

        for (int i = 0; i < ids.length; i++) {
            TextView tv = (TextView) popupView.findViewById(ids[i]);
            // 单行显示：宽度已按内容计算，保证完整不省略
            tv.setMaxLines(1);
            tv.setTextColor(i == checked ? accent : normal);
            tv.setTypeface(null, i == checked ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(radius);
            bg.setColor(i == checked ? accentSoft : 0x00000000);
            tv.setBackground(bg);
        }

        for (int i = 0; i < ids.length; i++) {
            if (onPicked != null) {
                final int finalI = i;
                ((TextView) popupView.findViewById(ids[i])).setOnClickListener(
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                onPicked.run();
                                pop.dismiss();
                            }
                        });
            }
        }

        // 弹层背景：液态玻璃卡片（圆角）
        android.graphics.drawable.GradientDrawable cardBg =
                new android.graphics.drawable.GradientDrawable();
        cardBg.setCornerRadius(
                Math.round(14 * getResources().getDisplayMetrics().density));
        cardBg.setColor(cPopup);
        popupView.setBackground(cardBg);

        popupView.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int popH = popupView.getMeasuredHeight();

        // 屏幕可视尺寸（用于居中定位）
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final int screenH = dm.heightPixels;

        popupView.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (pop.isShowing()) return;
                        popupView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        showPopupAt(pop, anchor, popH, openBelow,
                                center ? screenW : 0, center ? screenH : 0, popW);
                    }
                });

        // 兜底：GlobalLayout 若已错过，延迟直接弹出
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (pop.isShowing()) return;
                showPopupAt(pop, anchor, popH, openBelow,
                        center ? screenW : 0, center ? screenH : 0, popW);
            }
        }, 100);

        return pop;
    }

    private void showPopupAt(PopupWindow pop, View anchor, int popH, boolean openBelow,
                            int centerW, int centerH, int popW) {
        int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        int x, y;
        if (centerH > 0) {
            // 屏幕正中间：水平/垂直都居中
            x = centerW / 2 - popW / 2;
            y = centerH / 2 - popH / 2;
        } else if (openBelow) {
            x = loc[0];
            int gap = Math.round(8 * getResources().getDisplayMetrics().density);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            y = loc[1] + anchor.getHeight() + gap;
            if (y + popH > screenH - gap) {
                int above = loc[1] - popH - gap;
                y = above >= gap ? above : Math.max(gap, screenH - popH - gap);
            }
        } else {
            // 上方对齐：弹层水平居中于 anchor
            x = loc[0] + anchor.getWidth() / 2 - popW / 2;
            y = loc[1] - popH - 8;
            if (y < 0) y = loc[1] + anchor.getHeight() + 8;
        }
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }

    // ---------------------------------------------------------------- 目录 / 列表

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) {
            trackCount.setText("无法打开目录选择器：" + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_TREE && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Throwable ignored) {
            }
            // 目录是否已添加过
            final boolean existed = existsFolder(tree.toString());
            if (existed) {
                toast("该目录已添加，已自动勾选");
                // 修正：之前传的是 false，实际把目录取消勾选了
                markActive(tree.toString(), true);
                updateFoldersButton();
                loadActiveFolders();
            } else {
                showFolderAddDialog(tree);
            }
        }
    }

    /** 选完目录后弹出确认框：是否包含子文件夹 + 是否加入播放列表。 */
    private void showFolderAddDialog(final Uri tree) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(R.layout.dialog_folder_add);

        TextView title = (TextView) d.findViewById(R.id.folder_add_title);
        title.setText("已选择目录：\n" + labelOf(tree));
        title.setLineSpacing(dp(2), 1f);
        title.setTextColor(cText1);
        themeDialogCard(d);
        final CheckBox recursiveBox = (CheckBox) d.findViewById(R.id.folder_add_recursive);
        recursiveBox.setTextColor(cText1);
        recursiveBox.setButtonTintList(android.content.res.ColorStateList.valueOf(cAccent));
        android.widget.Button addCancel =
                (android.widget.Button) d.findViewById(R.id.folder_add_cancel);
        android.widget.Button addOk =
                (android.widget.Button) d.findViewById(R.id.folder_add_ok);
        addCancel.setTextColor(cText2);
        addOk.setTextColor(cAccent);
        applyPill(addCancel, cPill, 19f);
        applyPill(addOk, cPill, 19f);
        d.findViewById(R.id.folder_add_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        d.findViewById(R.id.folder_add_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                addFolder(tree, recursiveBox.isChecked());
            }
        });

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
            int sw = getResources().getDisplayMetrics().widthPixels;
            int sh = getResources().getDisplayMetrics().heightPixels;
            w.setLayout(Math.round(sw * 0.86f), Math.round(sh * 0.9f));
        }
        d.show();
    }

    /** 添加目录到已添加列表，并默认勾选加入播放列表。 */
    private void addFolder(Uri tree, boolean recursive) {
        java.util.List<Store.Folder> folders = new java.util.ArrayList<Store.Folder>(
                Store.loadFolders(this));
        for (int i = folders.size() - 1; i >= 0; i--) {
            if (folders.get(i).uri.equals(tree.toString())) {
                folders.remove(i); // 重复 uri：保留最新的递归设置
            }
        }
        folders.add(new Store.Folder(tree.toString(), recursive));
        Store.saveFolders(this, folders);
        markActive(tree.toString(), true);
        updateFoldersButton();
        toast("已添加「" + labelOf(tree) + "」" + (recursive ? "（含子文件夹）" : "（仅本层）"));
        loadActiveFolders();
    }

    /** 已添加目录数 > 0 时，目录按钮显示最前一个目录标签（多目录时加数量角标）。 */
    private boolean existsFolder(String uri) {
        for (Store.Folder f : Store.loadFolders(this)) {
            if (f.uri.equals(uri)) {
                return true;
            }
        }
        return false;
    }

    /** 目录按钮文字：最前目录的最后一层目录名 + 数量（多目录时）；无目录显示「目录」。 */
    private String folderLabel() {
        java.util.List<Store.Folder> folders = Store.loadFolders(this);
        if (folders.isEmpty()) {
            return "目录";
        }
        String first = lastSegment(labelOf(Uri.parse(folders.get(0).uri)));
        return folders.size() == 1 ? first : first + " ·" + folders.size();
    }

    /** 取路径最后一层目录名（如 /storage/emulated/0/音乐 → 音乐）。 */
    private String lastSegment(String path) {
        if (path == null || path.isEmpty()) {
            return "目录";
        }
        int i = path.lastIndexOf('/');
        String seg = i >= 0 ? path.substring(i + 1) : path;
        return seg.isEmpty() ? "目录" : seg;
    }

    /** 目录按钮末尾挂向下箭头（切换菜单提示），色跟随强调色。 */
    private void applyFolderButtonArrow() {
        try {
            android.graphics.drawable.Drawable arrow =
                    getResources().getDrawable(R.drawable.ic_chevron_down, null);
            if (arrow != null) {
                int sz = dp(14);
                arrow.setBounds(0, 0, sz, sz);
                arrow.setColorFilter(cAccent, android.graphics.PorterDuff.Mode.SRC_IN);
                // 追加在文字末尾：compound drawable 右侧
                btnFolders.setCompoundDrawables(null, null, arrow, null);
            }
        } catch (Throwable ignored) {
        }
    }

    private void updateFoldersButton() {
        btnFolders.setText(folderLabel());
        applyFolderButtonArrow();
    }
    /** 勾选/取消单个目录：勾选则加入 active 集合，取消则移除；刷新列表。 */
    private void markActive(String uri, boolean active) {
        java.util.Set<String> act = Store.loadActiveFolders(this);
        if (act == null) {
            act = allFolderUris();
        }
        if (active) {
            act.add(uri);
        } else {
            act.remove(uri);
        }
        Store.saveActiveFolders(this, act);
    }

    private java.util.Set<String> allFolderUris() {
        java.util.Set<String> all = new java.util.HashSet<String>();
        for (Store.Folder f : Store.loadFolders(this)) {
            all.add(f.uri);
        }
        for (Store.RemoteFolder f : Store.loadRemoteFolders(this)) {
            all.add(keyOfRemote(f.type, f.base));
        }
        return all;
    }

    /** 目录切换按钮下方弹菜单：已添加目录可单/多选，勾选后列表实时更新。 */
    private void showFoldersPopup(View anchor) {
        final java.util.List<Store.Folder> folders = Store.loadFolders(this);
        final java.util.List<Store.RemoteFolder> remotes = Store.loadRemoteFolders(this);
        if (folders.isEmpty() && remotes.isEmpty()) {
            toast("还没有添加目录，先点「添加」选择目录");
            return;
        }
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active == null) {
            active = allFolderUris();
        }

        final View popupView = LayoutInflater.from(this).inflate(R.layout.popup_folders, null);
        final LinearLayout rows = (LinearLayout) popupView.findViewById(R.id.folder_rows);
        rows.removeAllViews();

        // 顶部：所有文件夹混合排序开关
        final CheckBox mixBox = (CheckBox) popupView.findViewById(R.id.folder_mixed_sort);
        mixBox.setButtonDrawable(0);
        mixBox.setChecked(mixedSort);
        applyHeaderCheckboxStyle(mixBox, mixedSort);
        mixBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mixedSort = mixBox.isChecked();
                Store.saveMixedSort(MainActivity.this, mixedSort);
                applyHeaderCheckboxStyle(mixBox, mixedSort);
                applySort();
                updateStatus();
                toast(mixedSort ? "混合排序：所有目录合并排序" : "混合排序已关：按文件夹分组排序");
            }
        });

        final java.util.Set<String> picked = new java.util.HashSet<String>(active);
        rows.setClipChildren(false);
        rows.setClipToPadding(false);
        final Set<View> deleted = new HashSet<View>();
        populateFolderRows(rows, folders, picked, deleted);
        populateRemoteRows(rows, remotes, picked, anchor);

        dismissAllPopups();
        final PopupWindow pop = new PopupWindow(popupView,
                Math.round(300 * getResources().getDisplayMetrics().density),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pop.setOutsideTouchable(true);
        pop.setFocusable(true);
        android.graphics.drawable.GradientDrawable cardBg =
                new android.graphics.drawable.GradientDrawable();
        cardBg.setCornerRadius(dp(14));
        cardBg.setColor(cPopup);
        popupView.setBackground(cardBg);

        android.widget.Button applyBtn =
                (android.widget.Button) popupView.findViewById(R.id.folders_apply);
        applyBtn.setTextColor(cAccent);
        applyPill(applyBtn, cPill, 19f);
        applyBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pop.dismiss();
                        foldersPopup = null;
                        Store.saveActiveFolders(MainActivity.this, picked);
                        loadActiveFolders();
                    }
                });

        popupView.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int popH = popupView.getMeasuredHeight();
        final int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        int x = loc[0];
        int gap = dp(8);
        int y = loc[1] + anchor.getHeight() + gap;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        if (y + popH > screenH - gap) {
            int above = loc[1] - popH - gap;
            y = above >= gap ? above : Math.max(gap, screenH - popH - gap);
        }
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
        foldersPopup = pop;
    }

    /** 目录行手势：
     *  - 左滑（水平位移 > 8dp 且水平占优）→ 跟手展开删除按钮，松手回弹
     *  - 长按 400ms 弹起 → 上下拖动，悬浮行跟手、中间行挤压让位；松手落位
     *  落位不改视图树：只改数据，等动画结束再整段重建，避免事件分发中改子 View 结构 */
    private void attachRowSwipe(final FrameLayout slide, final CheckBox row,
                                final TextView del, final int delW, final Store.Folder f,
                                final Set<String> picked, final LinearLayout rows,
                                final Set<View> deleted, final List<Store.Folder> folders) {
        final int threshold = delW / 2;
        final float[] st = new float[3];   // downX / downY / baseTx
        final int[] dir = new int[1];      // -1 左滑展开 / +1 右滑收起
        final int[] lifted = { 0 };
        final int[] dragging = { 0 };
        final int[] fromIdx = { -1 };
        final int[] toIdx = { -1 };
        final Handler h = new Handler(Looper.getMainLooper());

        final Runnable onLongPress = new Runnable() {
            @Override
            public void run() {
                int idx = rows.indexOfChild(slide);
                if (idx < 0) return;
                fromIdx[0] = idx;
                toIdx[0] = idx;
                lifted[0] = 1;
                slide.animate().scaleX(1.04f).scaleY(1.04f).setDuration(110).start();
                slide.setElevation(dp(8));
                slide.setAlpha(0.94f);
                row.setPressed(true);
            }
        };

        row.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                try {
                    switch (ev.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            st[0] = ev.getRawX();
                            st[1] = ev.getRawY();
                            st[2] = row.getTranslationX();
                            dir[0] = 0;
                            lifted[0] = 0;
                            dragging[0] = 0;
                            h.removeCallbacks(onLongPress);
                            h.postDelayed(onLongPress, 400);
                            return false;
                        case MotionEvent.ACTION_MOVE: {
                            float dx = ev.getRawX() - st[0];
                            float dy = ev.getRawY() - st[1];
                            if (lifted[0] == 1) {
                                if (dragging[0] == 0 && Math.abs(dy) < dp(4)) {
                                    return true;
                                }
                                dragging[0] = 1;
                                int total = rows.getChildCount();
                                int[] hts = new int[total];
                                for (int i = 0; i < total; i++) {
                                    hts[i] = rows.getChildAt(i).getHeight();
                                }
                                int from = fromIdx[0];
                                toIdx[0] = computeDragTarget(from, (int) dy, hts, total);
                                applyDragVisual(rows, from, toIdx[0], hts, total, (int) dy);
                                return true;
                            }
                            if (dir[0] == 0) {
                                if (Math.abs(dx) > dp(8) && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                                    if (st[2] > -threshold) {
                                        if (dx < 0) dir[0] = -1;
                                    } else {
                                        if (dx > 0) dir[0] = +1;
                                    }
                                }
                            }
                            if (dir[0] != 0) {
                                h.removeCallbacks(onLongPress);
                                float tx = st[2] + dx;
                                if (tx > 0) tx = 0;
                                if (tx < -delW) tx = -delW;
                                moveRow(row, del, tx, delW);
                                return true;
                            }
                            if (Math.abs(dx) > dp(10) || Math.abs(dy) > dp(10)) {
                                h.removeCallbacks(onLongPress);
                            }
                            return false;
                        }
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            h.removeCallbacks(onLongPress);
                            row.setPressed(false);
                            if (dragging[0] == 1) {
                                dropRow(slide, rows, folders, picked, deleted,
                                        fromIdx[0], toIdx[0]);
                                dragging[0] = 0;
                                lifted[0] = 0;
                                fromIdx[0] = -1;
                                toIdx[0] = -1;
                                return true;
                            }
                            if (lifted[0] == 1) {
                                // 长按后未拖动：撤销弹起，交回点击
                                lifted[0] = 0;
                                slide.animate().scaleX(1f).scaleY(1f).alpha(1f)
                                        .setDuration(110).start();
                                slide.setElevation(0);
                                return false;
                            }
                            if (dir[0] != 0) {
                                boolean open = row.getTranslationX() <= -threshold;
                                settleRow(row, del, open ? -delW : 0f, delW);
                                dir[0] = 0;
                                return true;
                            }
                            return false;
                        default:
                            return false;
                    }
                } catch (Throwable t) {
                    logCrash("folder-row-touch action=" + ev.getActionMasked(), t);
                    try {
                        toast("手势出错：" + t.getClass().getSimpleName());
                    } catch (Throwable ignored) {
                    }
                    return false;
                }
            }
        });

        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    final List<Store.Folder> remaining = new ArrayList<Store.Folder>();
                    for (Store.Folder ff : Store.loadFolders(MainActivity.this)) {
                        if (!ff.uri.equals(f.uri)) {
                            remaining.add(ff);
                        }
                    }
                    Store.saveFolders(MainActivity.this, remaining);
                    picked.remove(f.uri);
                    deleted.add(slide);
                    updateFoldersButton();
                    toast("已删除目录：" + labelOf(Uri.parse(f.uri)));
                    rows.post(new Runnable() {
                        @Override
                        public void run() {
                            populateFolderRows(rows, remaining, picked, deleted);
                            if (!mixedSort) {
                                loadActiveFolders();
                            }
                        }
                    });
                } catch (Throwable t) {
                    logCrash("folder-row-delete", t);
                }
            }
        });
    }

    /** 构建（或重建）目录勾选行。弹窗首次打开、删除、拖拽落位后都走这里。 */
    private void populateFolderRows(final LinearLayout rows, final List<Store.Folder> folders,
                                    final Set<String> picked, final Set<View> deleted) {
        rows.setClipChildren(false);
        rows.setClipToPadding(false);
        rows.removeAllViews();
        final int delBtnW = dp(52);
        for (final Store.Folder f : folders) {
            final FrameLayout slide = new FrameLayout(this);
            slide.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            slide.setClipChildren(true);
            slide.setTag(f.uri);

            final CheckBox row = (CheckBox) getLayoutInflater()
                    .inflate(R.layout.popup_folder_row, slide, false);
            row.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            String label = labelOf(Uri.parse(f.uri)) + (f.recursive ? "" : "（仅本层）");
            row.setText(label);
            row.setTextColor(cText1);
            row.setPadding(dp(14), dp(12), dp(12), dp(12));
            row.setCompoundDrawablePadding(dp(12));
            row.setTextSize(15);
            final boolean on = picked.contains(f.uri);
            row.setChecked(on);
            row.setTypeface(null, on ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            row.setButtonDrawable(0);
            applyRowCheckboxStyle(row, on);
            slide.addView(row);

            final TextView del = new TextView(this);
            del.setText("删除");
            del.setTextColor(0xFFFFFFFF);
            del.setTextSize(13);
            del.setGravity(Gravity.CENTER);
            del.setPadding(dp(6), 0, dp(6), 0);
            del.setBackgroundResource(R.drawable.bg_folder_delete);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    delBtnW, ViewGroup.LayoutParams.MATCH_PARENT);
            dlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            del.setLayoutParams(dlp);
            slide.addView(del);
            del.setTranslationX(delBtnW);   // 藏到裁剪区外

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (row.getTranslationX() < -dp(2)) {
                        settleRow(row, del, 0f, delBtnW);
                        return;
                    }
                    boolean now = !picked.contains(f.uri);
                    if (now) {
                        picked.add(f.uri);
                    } else {
                        picked.remove(f.uri);
                    }
                    applyRowCheckboxStyle(row, now);
                }
            });

            attachRowSwipe(slide, row, del, delBtnW, f, picked, rows, deleted, folders);
            rows.addView(slide);
        }
    }

    /** 松手：先把悬浮行动画到目标槽位，再延迟重建视图并落盘新顺序。 */
    private void dropRow(final FrameLayout slide, final LinearLayout rows,
                         final List<Store.Folder> folders, final Set<String> picked,
                         final Set<View> deleted, final int from, final int to) {
        int total = rows.getChildCount();
        int[] hts = new int[total];
        for (int i = 0; i < total; i++) {
            hts[i] = rows.getChildAt(i).getHeight();
        }
        slide.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(110).start();
        slide.setElevation(0);

        int dyTarget = 0;
        if (to > from) {
            for (int i = from + 1; i <= to && i < total; i++) {
                dyTarget += hts[i];
            }
        } else if (to < from && to >= 0) {
            for (int i = to; i < from; i++) {
                dyTarget -= hts[i];
            }
        }
        slide.animate().translationY(dyTarget).setDuration(160)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f)).start();

        if (from < 0 || to < 0 || from == to || from >= folders.size()) {
            // 没换位：等回弹动画结束把位移清零
            rows.postDelayed(new Runnable() {
                @Override
                public void run() {
                    for (int i = 0; i < rows.getChildCount(); i++) {
                        rows.getChildAt(i).animate().translationY(0f).setDuration(120).start();
                    }
                }
            }, 170);
            return;
        }

        final List<Store.Folder> next = new ArrayList<Store.Folder>(folders);
        Store.Folder moved = next.remove(from);
        int t = Math.max(0, Math.min(to, next.size()));
        next.add(t, moved);
        try {
            Store.saveFolders(this, next);
            updateFoldersButton();
        } catch (Throwable ex) {
            logCrash("saveDragOrder", ex);
        }
        // 动画结束后重建：位置一致，视觉无跳变，且不在手势中改视图树
        rows.postDelayed(new Runnable() {
            @Override
            public void run() {
                populateFolderRows(rows, next, picked, deleted);
                // 分组排序时，目录先后顺序就是列表分块顺序，顺序变了要重扫
                if (!mixedSort) {
                    loadActiveFolders();
                }
            }
        }, 200);
    }

    /** 跟手平移目录行与删除按钮（删除按钮 = row 平移量 + 按钮宽，从右侧滑入/滑出）。 */
    private void moveRow(CheckBox row, TextView del, float tx, int delW) {
        row.setTranslationX(tx);
        del.setTranslationX(tx + delW);
    }

    /** 回弹到目标态（0=收起 / -delW=展开），删除按钮同步。 */
    private void settleRow(CheckBox row, TextView del, float target, int delW) {
        row.animate().translationX(target).setDuration(150)
                .setInterpolator(new OvershootInterpolator(0.6f)).start();
        del.animate().translationX(target + delW).setDuration(150)
                .setInterpolator(new OvershootInterpolator(0.6f)).start();
    }

    /** 根据纵向位移 dy 计算应落位的目标下标（越过相邻行中线即换位）。 */
    private int computeDragTarget(int from, int dy, int[] hts, int total) {
        int target = from;
        if (dy >= 0) {
            int moved = 0;
            for (int i = from + 1; i < total; i++) {
                moved += hts[i];
                if (dy >= moved - hts[i] / 2) {
                    target = i;
                } else {
                    break;
                }
            }
        } else {
            int moved = 0;
            int up = -dy;
            for (int i = from - 1; i >= 0; i--) {
                moved += hts[i];
                if (up >= moved - hts[i] / 2) {
                    target = i;
                } else {
                    break;
                }
            }
        }
        return target;
    }

    /** 拖拽中：悬浮行跟手 + 中间行挤压让位（每行恰好位移一个悬浮行高度）。 */
    private void applyDragVisual(LinearLayout rows, int from, int toIdx,
                                 int[] hts, int total, int dy) {
        int shiftBase = (from >= 0 && from < hts.length) ? hts[from] : 0;
        for (int i = 0; i < total; i++) {
            View child = rows.getChildAt(i);
            if (i == from) {
                continue;
            }
            float ty = 0f;
            if (from < toIdx && i > from && i <= toIdx) {
                ty = -shiftBase;
            } else if (from > toIdx && i >= toIdx && i < from) {
                ty = shiftBase;
            }
            child.setTranslationY(ty);
        }
        // 悬浮行跟随手指，并限制在行容器范围内
        int baseTop = 0;
        for (int i = 0; i < from; i++) {
            baseTop += hts[i];
        }
        int totalH = 0;
        for (int i = 0; i < total; i++) {
            totalH += hts[i];
        }
        int floatTop = baseTop + dy;
        if (floatTop < 0) floatTop = 0;
        if (floatTop + shiftBase > totalH) floatTop = totalH - shiftBase;
        View dragged = rows.getChildAt(from);
        if (dragged != null) {
            dragged.setTranslationY(floatTop - baseTop);
        }
    }

    /** 行尾对勾：已选 = 紫色圆角实底+白色对勾；未选 = 透明圆角描边，行背景浅紫高亮。 */
    private void applyRowCheckboxStyle(final CheckBox row, final boolean on) {
        android.graphics.drawable.LayerDrawable ld =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{
                                checkboxFrame(on),
                                checkboxTick(on)});
        int sz = dp(22);
        ld.setBounds(0, 0, sz, sz);
        row.setCompoundDrawablesWithIntrinsicBounds(null, null, ld, null);
        row.setCompoundDrawablePadding(dp(12));
        row.setTypeface(null, on ? android.graphics.Typeface.BOLD
                : android.graphics.Typeface.NORMAL);
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(on ? cAccentSoft : 0x00000000);
        row.setBackground(bg);
    }

    /** 弹窗标题行右侧的小号开关：文字 + 缩小勾选框（无底色，选中文字变紫）。 */
    private void applyHeaderCheckboxStyle(final CheckBox box, final boolean on) {
        android.graphics.drawable.LayerDrawable ld =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{
                                checkboxFrame(on, 15),
                                checkboxTick(on, 15)});
        int sz = dp(15);
        ld.setBounds(0, 0, sz, sz);
        box.setCompoundDrawablesWithIntrinsicBounds(null, null, ld, null);
        box.setCompoundDrawablePadding(dp(5));
        box.setTypeface(null, android.graphics.Typeface.NORMAL);
        box.setTextColor(on ? cAccentText : cText2);
        box.setBackground(null);
    }

    /** 选择框外框：圆角描边，未选灰、已选紫。 */
    private android.graphics.drawable.Drawable checkboxFrame(boolean on) {
        return checkboxFrame(on, 22);
    }

    private android.graphics.drawable.Drawable checkboxFrame(boolean on, int sizeDp) {
        int sz = dp(sizeDp);
        float k = sizeDp / 22f;
        int stroke = Math.max(1, Math.round(dp(1) * k));
        int r = Math.max(2, Math.round(dp(6) * k));
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setColor(on ? cAccent : (isDark ? 0x668E8E93 : 0x59000000));
        final android.graphics.RectF rect = new android.graphics.RectF(
                stroke / 2f, stroke / 2f, sz - stroke / 2f, sz - stroke / 2f);
        final android.graphics.Paint fp = p;
        return new android.graphics.drawable.Drawable() {
            @Override
            public void draw(android.graphics.Canvas canvas) {
                canvas.drawRoundRect(rect, r, r, fp);
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter cf) {
            }

            @Override
            public int getIntrinsicWidth() {
                return sz;
            }

            @Override
            public int getIntrinsicHeight() {
                return sz;
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** 选择框内对勾：已选紫色，未选透明（占位，与外框同尺寸）。 */
    private android.graphics.drawable.Drawable checkboxTick(boolean on) {
        return checkboxTick(on, 22);
    }

    private android.graphics.drawable.Drawable checkboxTick(boolean on, int sizeDp) {
        int sz = dp(sizeDp);
        float k = sizeDp / 22f;
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setStyle(android.graphics.Paint.Style.STROKE);
        p.setStrokeWidth(dp(2f) * k);
        p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        p.setColor(on ? cAccent : 0x00000000);
        final android.graphics.Path path = new android.graphics.Path();
        path.moveTo(dp(6f) * k, dp(11f) * k);
        path.lineTo(dp(9.5f) * k, dp(14.5f) * k);
        path.lineTo(dp(16f) * k, dp(7f) * k);
        final android.graphics.Paint tp = p;
        return new android.graphics.drawable.Drawable() {
            @Override
            public void draw(android.graphics.Canvas canvas) {
                canvas.drawPath(path, tp);
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter cf) {
            }

            @Override
            public int getIntrinsicWidth() {
                return sz;
            }

            @Override
            public int getIntrinsicHeight() {
                return sz;
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }


    // ------------------------------------------------------------ 加载列表

    /** 按当前勾选的目录重新扫描，列表实时更新。 */
    private void loadActiveFolders() {
        if (scanning) {
            // 上一轮扫描未完成：记个标记，等这轮结束后再补扫一次，
            // 否则用户在扫描期间的勾选/取消操作会被静默丢掉
            pendingReload = true;
            return;
        }
        pendingReload = false;
        final java.util.List<Store.Folder> folders = Store.loadFolders(this);
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active == null) {
            active = allFolderUris();
            Store.saveActiveFolders(this, active);
        }
        java.util.List<Store.Folder> sel = new java.util.ArrayList<Store.Folder>();
        for (Store.Folder f : folders) {
            if (active.contains(f.uri)) {
                sel.add(f);
            }
        }
        java.util.List<Store.RemoteFolder> selRemote =
                new java.util.ArrayList<Store.RemoteFolder>();
        for (Store.RemoteFolder f : Store.loadRemoteFolders(this)) {
            if (active.contains(keyOfRemote(f.type, f.base))) {
                selRemote.add(f);
            }
        }

        final int total = sel.size() + selRemote.size();
        // 顶栏标签：单个显示名称，多个显示数量
        if (total == 0) {
            // 目录标签稍后由 updateStatus 统一写；先占位，避免扫到一半闪旧信息
            trackCount.setText("未勾选目录");
        } else if (total == 1) {
            if (sel.size() == 1) {
                trackCount.setText(labelOf(Uri.parse(sel.get(0).uri))
                        + (sel.get(0).recursive ? "" : "（仅本层）"));
            } else {
                Store.RemoteFolder rf = selRemote.get(0);
                trackCount.setText(remoteLabelOf(rf) + (rf.recursive ? "" : "（仅本层）"));
            }
        } else {
            String first = sel.isEmpty() ? remoteLabelOf(selRemote.get(0))
                    : labelOf(Uri.parse(sel.get(0).uri));
            trackCount.setText(total + " 个目录 · " + first + " 等");
        }

        if (total == 0) {
            tracks.clear();
            allTracks.clear();
            adapter.notifyDataSetChanged();
            trackCount.setText(R.string.no_audio);
            if (service != null) {
                service.clearPlaylist();
            }
            updateStatus();
            return;
        }

        // 逐个目录扫描（各自是否递归），按“目录列表顺序”落桶，再决定混合或分组排序
        scanning = true;
        trackCount.setText(R.string.scanning);
        final ArrayList<java.util.List<Track>> buckets =
                new ArrayList<java.util.List<Track>>(total);
        for (int i = 0; i < total; i++) {
            buckets.add(java.util.Collections.<Track>emptyList());
        }
        final java.util.concurrent.atomic.AtomicInteger doneCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger lostPerm =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final StringBuilder remoteFail = new StringBuilder();
        final Runnable finish = new Runnable() {
            @Override
            public void run() {
                if (!scanning || isFinishing() || isDestroyed()) {
                    return;
                }
                scanning = false;
                java.util.List<java.util.List<Track>> snapshot;
                synchronized (buckets) {
                    snapshot = new ArrayList<java.util.List<Track>>(buckets);
                }
                applyScanned(snapshot);
                if (lostPerm.get() > 0) {
                    // 之前这里静默跳过，用户只会觉得"文件莫名变少了"
                    toast("有 " + lostPerm.get() + " 个目录的访问权限已失效，请重新选择该目录授权");
                }
                if (remoteFail.length() > 0) {
                    toast(remoteFail.toString());
                }
                if (pendingReload) {
                    pendingReload = false;
                    loadActiveFolders();
                }
            }
        };
        for (int bi = 0; bi < sel.size(); bi++) {
            final Store.Folder f = sel.get(bi);
            final int bucketIndex = bi;
            final Uri u = Uri.parse(f.uri);
            if (!hasTreePermission(u)) {
                lostPerm.incrementAndGet();
                if (doneCount.incrementAndGet() == total) {
                    finish.run();
                }
                continue;
            }
            MediaScanner.scanAsync(this, u, f.recursive, new MediaScanner.Callback() {
                @Override
                public void onDone(java.util.List<Track> result) {
                    synchronized (buckets) {
                        // 按下标落位，保证结果顺序 == 目录列表顺序
                        buckets.set(bucketIndex, result);
                    }
                    if (doneCount.incrementAndGet() == total) {
                        finish.run();
                    }
                }
            });
        }
        for (int ri = 0; ri < selRemote.size(); ri++) {
            final Store.RemoteFolder rf = selRemote.get(ri);
            final int bucketIndex = sel.size() + ri;
            MediaScanner.scanRemote(rf, new MediaScanner.RemoteCallback() {
                @Override
                public void onDone(java.util.List<Track> list,
                                   java.util.Map<String, String> lyrics,
                                   int errorCount, String lastError) {
                    for (Track t : list) {
                        String lrc = lyrics.get(t.uri);
                        if (lrc != null) {
                            t.lyricsUri = lrc;
                        }
                    }
                    if (list.isEmpty() && errorCount > 0) {
                        String msg = remoteLabelOf(rf) + " 扫描失败"
                                + (lastError == null || lastError.isEmpty() ? "" : "：" + lastError);
                        if (remoteFail.length() > 0) {
                            remoteFail.append('\n');
                        }
                        remoteFail.append(msg);
                    }
                    synchronized (buckets) {
                        buckets.set(bucketIndex, list);
                    }
                    if (doneCount.incrementAndGet() == total) {
                        finish.run();
                    }
                }
            }, new MediaScanner.ScanProgress() {
                @Override
                public void onProgress(int count, String path) {
                    if (!scanning || isFinishing()) {
                        return;
                    }
                    String name = remoteLabelOf(rf);
                    if (path != null && !path.isEmpty()) {
                        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
                        name = name + "/" + p;
                    }
                    trackCount.setText("正在扫描 " + name + "… 已发现 " + count + " 个文件");
                }
            });
        }
    }

    /**
     * 汇总扫描结果：去重（同 uri 保留先来的）、过滤排除、排序、更新服务列表。
     * 混合排序：所有曲目放在一起按当前排序方式排；
     * 分组排序：每个目录内部单独排，再按目录列表顺序拼接。
     */
    private void applyScanned(java.util.List<java.util.List<Track>> buckets) {
        java.util.Set<String> seen = new java.util.HashSet<String>();
        final List<Track> result = new ArrayList<Track>();
        final HashMap<String, Integer> groups = new HashMap<String, Integer>();
        if (mixedSort) {
            List<Track> merged = new ArrayList<Track>();
            for (int bi = 0; bi < buckets.size(); bi++) {
                for (Track t : buckets.get(bi)) {
                    if (seen.add(t.uri)) {
                        merged.add(t);
                        groups.put(t.uri, bi);
                    }
                }
            }
            result.addAll(filterExcluded(merged));
        } else {
            for (int bi = 0; bi < buckets.size(); bi++) {
                List<Track> part = new ArrayList<Track>();
                for (Track t : buckets.get(bi)) {
                    if (seen.add(t.uri)) {
                        part.add(t);
                        groups.put(t.uri, bi);
                    }
                }
                part = filterExcluded(part);
                sortOne(part, currentSort);
                result.addAll(part);
            }
        }
        uriGroup.clear();
        uriGroup.putAll(groups);
        allTracks.clear();
        allTracks.addAll(result);
        if (mixedSort) {
            // 混合模式：全部曲目放在一起按当前排序方式重排
            sortTracks(allTracks, currentSort);
        }
        if (service != null) {
            // 播放队列始终用全量列表：搜索过滤只影响显示，不能把队列截断成搜索结果
            service.setPlaylist(new ArrayList<Track>(allTracks));
            service.setFolderKey(currentFolderKey());
        }
        refreshVisibleTracks();
        if (result.isEmpty()) {
            trackCount.setText(R.string.no_audio);
            return;
        }
        updateStatus();
        keepPlayingOrResume();
        jumpListToPlaying();
    }

    /** 按当前搜索状态刷新可见列表：有过滤词就重新过滤，否则恢复全量。 */
    private void refreshVisibleTracks() {
        if (searchExpanded && !searchFilter.isEmpty()) {
            applyFilteredList(searchFilter);
        } else {
            restoreFullTracks();
        }
    }

    /** 列表数据加载后，默认滚动到正在播放的文件所在行。 */
    private void jumpListToPlaying() {
        if (service == null || list == null || tracks.isEmpty()) {
            return;
        }
        Track cur = service.getCurrentTrack();
        final int idx = cur == null ? -1 : visibleIndexOf(cur.uri);
        if (idx < 0 || idx >= tracks.size()) {
            return;
        }
        highlighted = idx;
        adapter.notifyDataSetChanged();
        list.post(new Runnable() {
            @Override
            public void run() {
                list.setSelectionFromTop(idx, dp(8));
            }
        });
    }

    /** 当前曲目在“可见列表”里的下标（搜索过滤时与播放队列下标不一致）。 */
    private int visibleIndexOf(String uri) {
        if (uri == null) {
            return -1;
        }
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).uri.equals(uri)) {
                return i;
            }
        }
        return -1;
    }

    /** 当前曲目在播放队列（全量列表）里的下标。 */
    private int queueIndexOf(String uri) {
        if (uri == null) {
            return -1;
        }
        for (int i = 0; i < allTracks.size(); i++) {
            if (allTracks.get(i).uri.equals(uri)) {
                return i;
            }
        }
        return -1;
    }

    private void restoreAndLoad() {
        if (service == null) {
            return;
        }
        if (service.hasPlaylist()) {
            allTracks.clear();
            allTracks.addAll(service.getPlaylist());
            sortTracks(allTracks, currentSort);
            refreshVisibleTracks();
            trackCount.setText("共 " + allTracks.size() + " 首");
            jumpListToPlaying();
            return;
        }
        if (restoredOnce) {
            return;
        }
        restoredOnce = true;
        loadActiveFolders();
    }

    private void applySort() {
        if (allTracks.isEmpty()) {
            return;
        }
        sortTracks(allTracks, currentSort);
        if (service != null) {
            // 排序后把全量顺序同步给播放队列，正在播放的曲目按 uri 重新定位
            service.setPlaylist(new ArrayList<Track>(allTracks));
        }
        refreshVisibleTracks();
        updateStatus();
    }

    /** 状态栏用的排序说明：分组模式下追加“分组”提示。 */
    private String sortLabel() {
        return Store.sortLabel(this, currentSort) + (mixedSort ? "" : " · 按文件夹分组");
    }

    /** 对任意列表排序：混合模式整体排；分组模式先按所属目录分块，块内排序、块间按目录顺序。 */
    private void sortTracks(List<Track> list, int sort) {
        if (!mixedSort) {
            sortByGroup(list, sort);
            return;
        }
        sortOne(list, sort);
    }

    /** 单个分块内的排序（自定义顺序也按 uri 序列在这个块内生效）。 */
    private void sortOne(List<Track> list, int sort) {
        if (sort == Store.SORT_CUSTOM) {
            applyCustomOrder(list);
        } else {
            MediaScanner.sort(list, sort);
        }
    }

    /** 按“所属已选目录下标”分块排序后拼接；缺分组信息时退回按相对目录名分块。 */
    private void sortByGroup(List<Track> list, int sort) {
        final java.util.LinkedHashMap<String, List<Track>> groups =
                new java.util.LinkedHashMap<String, List<Track>>();
        java.util.List<String> keys = new java.util.ArrayList<String>();
        for (Track t : list) {
            Integer gi = uriGroup.get(t.uri);
            String key = gi != null
                    ? String.format(java.util.Locale.US, "#%06d", gi)
                    : "F:" + (t.folder == null ? "" : t.folder);
            List<Track> g = groups.get(key);
            if (g == null) {
                g = new ArrayList<Track>();
                groups.put(key, g);
                keys.add(key);
            }
            g.add(t);
        }
        Collections.sort(keys);
        final List<Track> out = new ArrayList<Track>(list.size());
        for (String key : keys) {
            List<Track> g = groups.get(key);
            sortOne(g, sort);
            out.addAll(g);
        }
        list.clear();
        list.addAll(out);
    }

    /** 按保存的 uri 顺序排列；列表中新出现（未记录）的曲目排在末尾，按名称。 */
    private void applyCustomOrder(List<Track> list) {
        final List<String> order = Store.loadCustomOrder(this);
        final HashMap<String, Integer> pos = new HashMap<String, Integer>();
        for (int i = 0; i < order.size(); i++) {
            pos.put(order.get(i), i);
        }
        Collections.sort(list, new Comparator<Track>() {
            @Override
            public int compare(Track a, Track b) {
                Integer ia = pos.get(a.uri);
                Integer ib = pos.get(b.uri);
                int va = ia == null ? Integer.MAX_VALUE : ia;
                int vb = ib == null ? Integer.MAX_VALUE : ib;
                if (va != vb) {
                    return va < vb ? -1 : 1;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private List<Track> filterExcluded(List<Track> in) {
        Set<String> ex = Store.loadExcluded(this);
        if (ex.isEmpty()) {
            return in;
        }
        ArrayList<Track> out = new ArrayList<Track>();
        for (Track t : in) {
            if (!ex.contains(t.uri)) {
                out.add(t);
            }
        }
        return out;
    }

    /** 当前勾选目录的合并播放记忆键：每个目录 uri + 是否递归。 */
    private String currentFolderKey() {
        java.util.List<Store.Folder> folders = Store.loadFolders(this);
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active == null) {
            active = allFolderUris();
        }
        java.util.List<Store.Folder> sel = new java.util.ArrayList<Store.Folder>();
        for (Store.Folder f : folders) {
            if (active.contains(f.uri)) {
                sel.add(f);
            }
        }
        java.util.Collections.sort(sel, new Comparator<Store.Folder>() {
            @Override
            public int compare(Store.Folder a, Store.Folder b) {
                int c = a.uri.compareTo(b.uri);
                return c != 0 ? c : (a.recursive == b.recursive ? 0 : (a.recursive ? 1 : -1));
            }
        });
        StringBuilder sb = new StringBuilder();
        for (Store.Folder f : sel) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(f.uri).append(f.recursive ? '1' : '0');
        }
        // 远端目录也参与记忆键，否则切远端目录会互相串进度
        java.util.List<Store.RemoteFolder> remoteSel = new java.util.ArrayList<Store.RemoteFolder>();
        for (Store.RemoteFolder f : Store.loadRemoteFolders(this)) {
            if (active.contains(keyOfRemote(f.type, f.base))) {
                remoteSel.add(f);
            }
        }
        if (!remoteSel.isEmpty()) {
            sb.append("||").append(remoteKeyFor(remoteSel));
        }
        return sb.toString();
    }

    private void resumeLast() {
        if (service == null || allTracks.isEmpty()) {
            return;
        }
        String key = currentFolderKey();
        Store.FolderPosition fp = Store.loadFolderPosition(this, key);
        int idx = -1;
        int pos = 0;
        if (fp != null && fp.uri != null && !fp.uri.isEmpty()) {
            for (int i = 0; i < allTracks.size(); i++) {
                if (allTracks.get(i).uri.equals(fp.uri)) {
                    idx = i;
                    pos = fp.positionMs;
                    break;
                }
            }
        }
        if (idx < 0) {
            idx = 0;
            pos = 0;
        }
        if (pos > 0) {
            service.playIndex(idx, pos, true);
        } else {
            service.playIndex(idx, 0, false);
        }
        service.startForegroundPlayback();
    }

    private boolean hasTreePermission(Uri tree) {
        try {
            for (android.content.UriPermission p
                    : getContentResolver().getPersistedUriPermissions()) {
                if (p.isReadPermission() && p.getUri().equals(tree)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private String labelOf(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            int c = id.indexOf(':');
            String path = c >= 0 ? id.substring(c + 1) : id;
            if (path == null || path.isEmpty()) {
                return "存储根目录";
            }
            return path;
        } catch (Throwable t) {
            return String.valueOf(tree);
        }
    }

    // ---------------------------------------------------------------- 远端目录

    private String keyOfRemote(int type, String base) {
        return (type == Track.SRC_WEBDAV ? "webdav:" : "smb:") + base;
    }

    /** 「＋」按钮：先选来源类型（本地目录 / WebDAV / Samba）。 */
    private void showAddSourcePopup() {
        final View popupView = LayoutInflater.from(this).inflate(R.layout.dialog_add_source, null);
        final View card = popupView.findViewById(R.id.card_add_source);
        TextView local = (TextView) card.findViewById(R.id.add_source_local);
        TextView webdav = (TextView) card.findViewById(R.id.add_source_webdav);
        TextView smb = (TextView) card.findViewById(R.id.add_source_smb);
        local.setTextColor(cText1);
        webdav.setTextColor(cText1);
        smb.setTextColor(cText1);
        final int[] ids = {R.id.add_source_local, R.id.add_source_webdav, R.id.add_source_smb};
        final String[] labels = {"本地目录", "WebDAV", "Samba"};
        dismissAllPopups();
        final PopupWindow pop = buildListPopup(btnPick, popupView, ids, labels, -1,
                true, false, 0, null);
        local.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pop.dismiss();
                pickFolder();
            }
        });
        webdav.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pop.dismiss();
                showRemoteDialog(Track.SRC_WEBDAV, null, null);
            }
        });
        smb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pop.dismiss();
                showRemoteDialog(Track.SRC_SMB, null, null);
            }
        });
        trackPopup = pop;
    }

    /** 添加/编辑远端目录的对话框。existing 非空表示编辑。 */
    private void showRemoteDialog(final int type, final Store.RemoteFolder existing,
                                  final View anchor) {
        final boolean webdav = type == Track.SRC_WEBDAV;
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(R.layout.dialog_remote_add);
        themeDialogCard(d);

        TextView title = (TextView) d.findViewById(R.id.remote_add_title);
        title.setTextColor(cText1);
        title.setText((existing != null ? "编辑 " : "添加 ") + (webdav ? "WebDAV 目录" : "Samba 目录"));
        TextView hint = (TextView) d.findViewById(R.id.remote_add_hint);
        hint.setTextColor(cText2);
        hint.setText(webdav ? "例如 http://nas:8096/music 或 https://host/dav/music"
                : "例如 192.168.1.10/music（host/share）");

        final EditText uriIn = (EditText) d.findViewById(R.id.remote_add_uri);
        final EditText userIn = (EditText) d.findViewById(R.id.remote_add_user);
        final EditText passIn = (EditText) d.findViewById(R.id.remote_add_pass);
        final CheckBox recBox = (CheckBox) d.findViewById(R.id.remote_add_recursive);
        EditText[] inputs = {uriIn, userIn, passIn};
        for (EditText e : inputs) {
            e.setTextColor(cText1);
            e.setHintTextColor(cText2);
            e.setBackground(null);
        }
        userIn.setHint(webdav ? "用户名（可空=匿名）" : "SMB 用户名");
        passIn.setHint("密码（加密保存）");
        recBox.setChecked(true);
        if (existing != null) {
            uriIn.setText(existing.base);
            userIn.setText(existing.user);
            passIn.setText(existing.pass);
            recBox.setChecked(existing.recursive);
        }
        recBox.setTextColor(cText1);
        recBox.setButtonTintList(android.content.res.ColorStateList.valueOf(cAccent));
        final TextView status = (TextView) d.findViewById(R.id.remote_add_status);
        status.setTextColor(cText2);
        android.widget.Button cancel = (android.widget.Button) d.findViewById(R.id.remote_add_cancel);
        final android.widget.Button test = (android.widget.Button) d.findViewById(R.id.remote_add_test);
        android.widget.Button ok = (android.widget.Button) d.findViewById(R.id.remote_add_btn);
        cancel.setTextColor(cText2);
        test.setTextColor(cAccent);
        ok.setTextColor(cAccent);
        if (existing != null) {
            ok.setText("保存");
        }
        applyPill(cancel, cPill, 19f);
        applyPill(test, cPill, 19f);
        applyPill(ok, cPill, 19f);

        test.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String base = uriIn.getText().toString().trim();
                if (base.isEmpty()) {
                    toast(webdav ? "请输入 WebDAV 地址" : "请输入 Samba 地址");
                    return;
                }
                final String user = userIn.getText().toString().trim();
                final String pass = passIn.getText().toString().trim();
                test.setEnabled(false);
                status.setVisibility(View.VISIBLE);
                status.setTextColor(cText2);
                status.setText("正在测试连接…");
                MediaScanner.probeRemote(type, base, user, pass, new MediaScanner.ProbeCallback() {
                    @Override
                    public void onDone(boolean ok2, String message) {
                        try {
                            if (!d.isShowing()) {
                                return;
                            }
                            test.setEnabled(true);
                            status.setVisibility(View.VISIBLE);
                            status.setTextColor(ok2 ? cAccent : 0xFFFF4D4D);
                            status.setText((ok2 ? "✓ " : "✗ ") + message);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        });
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String base = uriIn.getText().toString().trim();
                if (base.isEmpty()) {
                    toast(webdav ? "请输入 WebDAV 地址" : "请输入 Samba 地址");
                    return;
                }
                String user = userIn.getText().toString().trim();
                String pass = passIn.getText().toString().trim();
                d.dismiss();
                if (existing != null) {
                    updateRemoteFolder(existing, base, user, pass, recBox.isChecked(), anchor);
                } else {
                    addRemoteFolder(type, base, user, pass, recBox.isChecked());
                }
            }
        });

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setLayout(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private void addRemoteFolder(int type, String base, String user, String pass, boolean recursive) {
        java.util.List<Store.RemoteFolder> list = new java.util.ArrayList<Store.RemoteFolder>(
                Store.loadRemoteFolders(this));
        for (Store.RemoteFolder f : list) {
            if (f.type == type && f.base.equals(base)) {
                toast("该远端目录已添加");
                return;
            }
        }
        list.add(new Store.RemoteFolder(base, user, pass, recursive, type));
        Store.saveRemoteFolders(this, list);
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active == null) {
            active = allFolderUris();
        }
        active.add(keyOfRemote(type, base));
        Store.saveActiveFolders(this, active);
        toast("已添加，正在扫描…");
        loadActiveFolders();
    }

    private void updateRemoteFolder(Store.RemoteFolder old, String base, String user, String pass,
                                    boolean recursive, View anchor) {
        java.util.List<Store.RemoteFolder> list = new java.util.ArrayList<Store.RemoteFolder>(
                Store.loadRemoteFolders(this));
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            Store.RemoteFolder f = list.get(i);
            if (f.type == old.type && f.base.equals(old.base)) {
                list.set(i, new Store.RemoteFolder(base, user, pass, recursive, f.type));
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            addRemoteFolder(old.type, base, user, pass, recursive);
            return;
        }
        Store.saveRemoteFolders(this, list);
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active != null && active.remove(keyOfRemote(old.type, old.base))) {
            active.add(keyOfRemote(old.type, base));
            Store.saveActiveFolders(this, active);
        }
        toast("已保存，正在重新扫描…");
        loadActiveFolders();
        if (anchor != null) {
            dismissAllPopups();
            showFoldersPopup(anchor);
        }
    }

    private void updateRemoteRecursive(Store.RemoteFolder rf, boolean recursive) {
        java.util.List<Store.RemoteFolder> list = new java.util.ArrayList<Store.RemoteFolder>(
                Store.loadRemoteFolders(this));
        for (int i = 0; i < list.size(); i++) {
            Store.RemoteFolder f = list.get(i);
            if (f.type == rf.type && f.base.equals(rf.base)) {
                list.set(i, new Store.RemoteFolder(f.base, f.user, f.pass, recursive, f.type));
            }
        }
        Store.saveRemoteFolders(this, list);
        toast(recursive ? "已开启：包含子文件夹" : "已关闭：仅扫描本层");
        loadActiveFolders();
    }

    private void deleteRemoteFolder(Store.RemoteFolder rf) {
        java.util.List<Store.RemoteFolder> list = new java.util.ArrayList<Store.RemoteFolder>(
                Store.loadRemoteFolders(this));
        for (int i = list.size() - 1; i >= 0; i--) {
            Store.RemoteFolder f = list.get(i);
            if (f.type == rf.type && f.base.equals(rf.base)) {
                list.remove(i);
            }
        }
        Store.saveRemoteFolders(this, list);
        java.util.Set<String> active = Store.loadActiveFolders(this);
        if (active != null) {
            active.remove(keyOfRemote(rf.type, rf.base));
            Store.saveActiveFolders(this, active);
        }
        toast("已删除远端目录");
        loadActiveFolders();
    }

    /** 远端目录的显示名：去掉协议头，取最后一段。 */
    private static String remoteName(Store.RemoteFolder rf) {
        String s = rf.base == null ? "" : rf.base.trim();
        if (s.startsWith("smb://")) {
            s = s.substring(6);
        }
        if (s.startsWith("http://")) {
            s = s.substring(7);
        }
        if (s.startsWith("https://")) {
            s = s.substring(8);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        int slash = s.lastIndexOf('/');
        return (slash < 0 || slash + 1 >= s.length()) ? s : s.substring(slash + 1);
    }

    private String remoteLabelOf(Store.RemoteFolder rf) {
        String n = remoteName(rf);
        return n.isEmpty() ? rf.base : n;
    }

    private static String remoteKeyFor(java.util.List<Store.RemoteFolder> list) {
        StringBuilder sb = new StringBuilder();
        for (Store.RemoteFolder f : list) {
            sb.append(f.type).append(':').append(f.base).append(f.recursive ? '1' : '0').append(';');
        }
        return sb.toString();
    }

    /** 目录弹层里的远端行：勾选 + 左滑删除 + 长按菜单（编辑/切换递归/删除）。 */
    private void populateRemoteRows(final LinearLayout rows, final java.util.List<Store.RemoteFolder> list,
                                    final Set<String> picked, final View anchor) {
        final int delBtnW = dp(52);
        for (final Store.RemoteFolder rf : list) {
            final String key = keyOfRemote(rf.type, rf.base);
            final FrameLayout slide = new FrameLayout(this);
            slide.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            slide.setClipChildren(true);

            final CheckBox row = (CheckBox) getLayoutInflater()
                    .inflate(R.layout.popup_folder_row, slide, false);
            row.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setText((rf.type == Track.SRC_WEBDAV ? "WebDAV · " : "Samba · ") + remoteLabelOf(rf)
                    + (rf.recursive ? "" : "（仅本层）"));
            row.setTextColor(cText1);
            row.setPadding(dp(14), dp(12), dp(12), dp(12));
            row.setCompoundDrawablePadding(dp(12));
            row.setTextSize(15);
            final boolean on = picked.contains(key);
            row.setChecked(on);
            row.setButtonDrawable(0);
            applyRowCheckboxStyle(row, on);
            slide.addView(row);

            final TextView del = new TextView(this);
            del.setText("删除");
            del.setTextColor(0xFFFFFFFF);
            del.setTextSize(13);
            del.setGravity(Gravity.CENTER);
            del.setPadding(dp(6), 0, dp(6), 0);
            del.setBackgroundResource(R.drawable.bg_folder_delete);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                    delBtnW, ViewGroup.LayoutParams.MATCH_PARENT);
            dlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            del.setLayoutParams(dlp);
            slide.addView(del);
            del.setTranslationX(delBtnW);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (row.getTranslationX() < -dp(2)) {
                        settleRow(row, del, 0f, delBtnW);
                        return;
                    }
                    boolean now = !picked.contains(key);
                    if (now) {
                        picked.add(key);
                    } else {
                        picked.remove(key);
                    }
                    applyRowCheckboxStyle(row, now);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    showRemoteRowMenu(rf, anchor);
                    return true;
                }
            });
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    picked.remove(key);
                    deleteRemoteFolder(rf);
                    rows.post(new Runnable() {
                        @Override
                        public void run() {
                            rows.removeView(slide);
                        }
                    });
                }
            });
            attachRemoteRowSwipe(row, del, delBtnW);
            rows.addView(slide);
        }
    }

    /** 远端行的左滑删除手势（比本地行简单：不支持拖动排序）。 */
    private void attachRemoteRowSwipe(final CheckBox row, final TextView del, final int delW) {
        final int threshold = delW / 2;
        final float[] st = new float[3];
        final int[] dir = new int[1];
        row.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                try {
                    switch (ev.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            st[0] = ev.getRawX();
                            st[1] = ev.getRawY();
                            st[2] = row.getTranslationX();
                            dir[0] = 0;
                            return false;
                        case MotionEvent.ACTION_MOVE: {
                            float dx = ev.getRawX() - st[0];
                            float dy = ev.getRawY() - st[1];
                            if (dir[0] == 0) {
                                if (Math.abs(dx) > dp(8) && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                                    if (st[2] > -threshold) {
                                        if (dx < 0) dir[0] = -1;
                                    } else if (dx > 0) {
                                        dir[0] = 1;
                                    }
                                }
                            }
                            if (dir[0] == 0) {
                                return false;
                            }
                            float tx = st[2] + dx;
                            if (tx > 0) tx = 0;
                            if (tx < -delW) tx = -delW;
                            moveRow(row, del, tx, delW);
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            if (dir[0] == 0) {
                                return false;
                            }
                            boolean open = row.getTranslationX() <= -threshold;
                            settleRow(row, del, open ? -delW : 0f, delW);
                            dir[0] = 0;
                            return true;
                        default:
                            return false;
                    }
                } catch (Throwable t) {
                    logCrash("remote-row-touch action=" + ev.getActionMasked(), t);
                    return false;
                }
            }
        });
    }

    private void showRemoteRowMenu(final Store.RemoteFolder rf, final View anchor) {
        final String[] items = {
                "编辑目录",
                rf.recursive ? "包含子文件夹（当前：是）" : "包含子文件夹（当前：否）",
                "删除该目录"
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle(remoteLabelOf(rf))
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (which == 0) {
                            dismissAllPopups();
                            showRemoteDialog(rf.type, rf, anchor);
                            return;
                        }
                        if (which == 1) {
                            updateRemoteRecursive(rf, !rf.recursive);
                        } else {
                            deleteRemoteFolder(rf);
                        }
                        dismissAllPopups();
                        if (anchor != null) {
                            showFoldersPopup(anchor);
                        }
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- 速度弹层

    private void showSpeedPopup(View anchor) {
        final float[] values = SPEEDS;
        int checked = service == null ? 1 : speedIndex(service.getSpeed());
        final View popupView = LayoutInflater.from(this).inflate(R.layout.popup_speed, null);
        final int[] ids = {R.id.spd_0, R.id.spd_1, R.id.spd_2, R.id.spd_3};
        final String[] labels = {"0.5x", "1.0x", "1.5x", "2.0x"};

        dismissAllPopups();
        final PopupWindow pop = buildListPopup(anchor, popupView, ids, labels, checked,
                false, false, 0, null);
        for (int i = 0; i < ids.length; i++) {
            final int idx = i;
            ((TextView) popupView.findViewById(ids[i])).setOnClickListener(
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            float s = values[idx];
                            if (service != null) service.setSpeed(s);
                            Store.saveSpeed(MainActivity.this, s);
                            btnSpeed.setText(formatSpeed(s));
                            speedPopup.dismiss();
                            speedPopup = null;
                        }
                    });
        }
        speedPopup = pop;
    }

    private void showSortPopup(View anchor) {
        int checked = -1;
        for (int i = 0; i < SORTS.length; i++) {
            if (SORTS[i] == currentSort) {
                checked = i;
                break;
            }
        }
        if (checked < 0) checked = 0;
        final View popupView = LayoutInflater.from(this).inflate(R.layout.popup_sort, null);
        final int[] ids = {R.id.srt_0, R.id.srt_1, R.id.srt_2,
                R.id.srt_3, R.id.srt_4, R.id.srt_5, R.id.srt_6, R.id.srt_7};
        final String[] labels = new String[ids.length];
        for (int i = 0; i < SORTS.length; i++) {
            labels[i] = Store.sortLabel(this, SORTS[i]);
        }
        final Set<String> excluded = Store.loadExcluded(this);
        labels[SORTS.length] = excluded.isEmpty()
                ? "" : "恢复已排除 (" + excluded.size() + ")";

        // 隐藏「恢复已排除」行要在测量之前，避免弹层留一条空白
        TextView restoreRow = (TextView) popupView.findViewById(R.id.srt_7);
        if (excluded.isEmpty()) {
            restoreRow.setVisibility(View.GONE);
        }

        dismissAllPopups();
        final PopupWindow pop = buildListPopup(anchor, popupView, ids, labels, checked,
                true, false, 0, null);
        for (int i = 0; i < SORTS.length; i++) {
            final int idx = i;
            ((TextView) popupView.findViewById(ids[i])).setOnClickListener(
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            currentSort = SORTS[idx];
                            Store.saveSort(MainActivity.this, currentSort);
                            if (currentSort == Store.SORT_CUSTOM) {
                                // 以当前显示顺序作为自定义排序的基础
                                saveCustomOrder();
                            }
                            btnSort.setText(Store.sortLabel(MainActivity.this, currentSort));
                            applySort();
                            sortPopup.dismiss();
                            sortPopup = null;
                            // 短暂显示具体排序标签，1.5s 后回退为「排序」
                            ui.removeCallbacks(sortLabelTimer);
                            ui.postDelayed(sortLabelTimer, 1500);
                        }
                    });
        }

        TextView restore = restoreRow;
        if (!excluded.isEmpty()) {
            restore.setVisibility(View.VISIBLE);
            restore.setTextColor(0xFFFF6B6B);
            restore.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (sortPopup != null) {
                        sortPopup.dismiss();
                        sortPopup = null;
                    }
                    restoreExcluded();
                }
            });
        }
        sortPopup = pop;
    }

    // ------------------------------------------------------- 长按菜单：排除/重命名/排序

    private void showTrackMenu(View anchor, final int position) {
        final Track t = tracks.get(position);
        final View popupView = LayoutInflater.from(this).inflate(R.layout.popup_track, null);
        final int[] ids = {R.id.trk_0, R.id.trk_1, R.id.trk_2, R.id.trk_3};
        final String[] labels = {"从当前列表排除", "拖动自定义排序", "重命名", "文件信息"};

        dismissAllPopups();
        final PopupWindow pop = buildListPopup(anchor, popupView, ids, labels, -1,
                true, false, 0, null);

        ((TextView) popupView.findViewById(ids[0])).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pop.dismiss();
                        excludeTrack(t, position);
                    }
                });
        ((TextView) popupView.findViewById(ids[1])).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pop.dismiss();
                        activateCustomSort();
                    }
                });
        ((TextView) popupView.findViewById(ids[2])).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pop.dismiss();
                        showRenameDialog(t, position);
                    }
                });
        ((TextView) popupView.findViewById(ids[3])).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pop.dismiss();
                        showFileInfoDialog(t);
                    }
                });
        trackPopup = pop;
    }

    private static String formatSize(long bytes) {
        if (bytes < 0) return "未知";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    /** 用户可见目录路径，如 /music/good、/download、/document/record。 */
    private String folderOfTrack(Track t) {
        String path = null;
        try {
            String id = DocumentsContract.getTreeDocumentId(Uri.parse(t.uri));
            int c = id.indexOf(':');
            String p = c >= 0 ? id.substring(c + 1) : id;
            if (p != null) {
                while (p.startsWith("/")) p = p.substring(1);
                while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            }
            path = p == null ? "" : p;
            if (t.folder != null && !t.folder.isEmpty()) {
                path = path.isEmpty() ? t.folder : path + "/" + t.folder;
            }
        } catch (Throwable ignored) {
            path = t.folder == null ? "" : t.folder;
        }
        return "/" + path;
    }

    private void addInfoRow(LinearLayout rows, String label, String value,
                            boolean strong) {
        TextView lv = new TextView(this);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lv.setLayoutParams(lp);
        lv.setText(label);
        lv.setTextSize(12);
        lv.setTextColor(cText2);
        lv.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        lv.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        rows.addView(lv);

        TextView vv = new TextView(this);
        android.widget.LinearLayout.LayoutParams vp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = dp(2);
        vv.setLayoutParams(vp);
        vv.setText(value);
        vv.setTextSize(15);
        if (strong) vv.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        vv.setTextColor(cText1);
        vv.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        vv.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        vv.setLineSpacing(dp(2), 1f);
        rows.addView(vv);
    }

    private void showFileInfoDialog(final Track t) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(R.layout.dialog_file_info);
        themeDialogCard(d);

        ((TextView) d.findViewById(R.id.fi_title)).setTextColor(cText1);
        ((TextView) d.findViewById(R.id.fi_ok)).setTextColor(cAccent);

        // 大小 / MIME
        long size = -1;
        String mime = null;
        try {
            Uri u = Uri.parse(t.uri);
            mime = getContentResolver().getType(u);
            android.database.Cursor c = getContentResolver().query(
                    u, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        int ci = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                        if (ci >= 0 && !c.isNull(ci)) size = c.getLong(ci);
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        String time = t.lastModified > 0
                ? new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                        .format(new java.util.Date(t.lastModified))
                : "未知";
        int dot = t.name.lastIndexOf('.');
        String ext = dot > 0 ? t.name.substring(dot + 1).toUpperCase(Locale.US) : "无扩展名";
        if (mime != null) ext = ext + " (" + mime + ")";

        LinearLayout rows = (LinearLayout) d.findViewById(R.id.fi_rows);
        rows.removeAllViews();
        addInfoRow(rows, "文件名", t.name, true);
        addInfoRow(rows, "大小", formatSize(size), false);
        addInfoRow(rows, "修改时间", time, false);
        addInfoRow(rows, "类型", ext, false);
        addInfoRow(rows, "所在目录", folderOfTrack(t), false);
        addInfoRow(rows, "歌词", t.lyricsUri != null ? "有同名 .lrc 歌词文件" : "无同名 .lrc 歌词文件", false);

        d.findViewById(R.id.fi_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
            w.setGravity(android.view.Gravity.CENTER);
            int sw = getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.round(sw * 0.86f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private void excludeTrack(Track t, int position) {
        Set<String> ex = Store.loadExcluded(this);
        ex.add(t.uri);
        Store.saveExcluded(this, ex);

        boolean isCurrent = service != null && service.getCurrentTrack() != null
                && service.getCurrentTrack().uri.equals(t.uri);
        // 全量列表和可见列表都要移除，否则关掉搜索后它又"回来"了
        allTracks.remove(t);
        if (position >= 0 && position < tracks.size() && tracks.get(position) == t) {
            tracks.remove(position);
        } else {
            tracks.remove(t);
        }
        if (currentSort == Store.SORT_CUSTOM) {
            saveCustomOrder();
        }
        if (service != null) {
            if (isCurrent) {
                service.clearPlaylist();
            }
            // 队列用全量列表（过滤只影响显示）
            service.setPlaylist(new ArrayList<Track>(allTracks));
        }
        adapter.notifyDataSetChanged();
        updateStatus();
        if (allTracks.isEmpty()) {
            trackCount.setText(R.string.no_audio);
        }
        toast("已从列表排除「" + t.name + "」");
    }

    private void showRenameDialog(final Track t, final int position) {
        int dot = t.name.lastIndexOf('.');
        final String ext = dot > 0 ? t.name.substring(dot) : "";
        String base = dot > 0 ? t.name.substring(0, dot) : t.name;

        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(R.layout.dialog_rename);

        themeDialogCard(d);
        TextView hint = (TextView) d.findViewById(R.id.rename_ext_hint);
        hint.setText(ext.isEmpty() ? "只修改文件名，扩展名不变"
                : "扩展名 " + ext + " 保持不变");
        hint.setTextColor(cText2);
        ((TextView) d.findViewById(R.id.rename_title)).setTextColor(cText1);
        ((TextView) d.findViewById(R.id.rename_cancel)).setTextColor(cText2);
        ((TextView) d.findViewById(R.id.rename_ok)).setTextColor(cAccent);
        final EditText input = (EditText) d.findViewById(R.id.rename_input);
        input.setTextColor(cText1);
        input.setHintTextColor(isDark ? 0xFF7C7C82 : 0xFF9A9AA2);
        applyGlass(input, isDark ? 0xFF3A3A3C : 0x0F000000, 10f);
        // 多行自动换行显示完整文件名；禁止输入换行
        input.setSingleLine(false);
        input.setMaxLines(99);
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override
            public void afterTextChanged(android.text.Editable s) {
                for (int i = s.length() - 1; i >= 0; i--) {
                    if (s.charAt(i) == '\n' || s.charAt(i) == '\r') {
                        s.delete(i, i + 1);
                    }
                }
            }
        });
        input.setText(base);
        try {
            input.setSelection(base.length());
        } catch (Throwable ignored) {
        }

        d.findViewById(R.id.rename_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        d.findViewById(R.id.rename_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                commitRename(d, input, t, position, ext);
            }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                commitRename(d, input, t, position, ext);
                return true;
            }
        });

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.62f);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            int sw = getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.round(sw * 0.86f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private void commitRename(Dialog d, EditText input, Track t, int position, String ext) {
        String base = input.getText().toString().trim();
        if (base.isEmpty()) {
            toast("文件名不能为空");
            return;
        }
        if (base.indexOf('/') >= 0) {
            toast("文件名不能包含 /");
            return;
        }
        d.dismiss();
        doRename(t, position, base + ext);
    }

    private void doRename(final Track t, final int position, String newName) {
        if (position < 0 || position >= tracks.size() || newName.equals(t.name)) {
            return;
        }
        try {
            Uri doc = Uri.parse(t.uri);
            Uri renamed = DocumentsContract.renameDocument(getContentResolver(), doc, newName);
            if (renamed == null) {
                // 有的文档提供方失败时返回 null 而不是抛异常，不能当成成功
                toast("重命名失败：系统没有返回新文件");
                return;
            }
            Track nt = new Track(renamed.toString(), newName, t.folder, t.lastModified, t.lyricsUri);
            tracks.set(position, nt);
            // 全量列表同步替换，否则关掉搜索或下次重扫前名字会"变回去"
            int qi = queueIndexOf(t.uri);
            if (qi >= 0) {
                allTracks.set(qi, nt);
            }

            boolean isCurrent = service != null && service.getCurrentTrack() != null
                    && service.getCurrentTrack().uri.equals(t.uri);
            int keepPos = service != null ? service.getPositionMs() : 0;
            boolean wasPlaying = service != null && service.isPlaying();

            if (currentSort == Store.SORT_CUSTOM) {
                saveCustomOrder();
            }
            if (service != null) {
                service.setPlaylist(new ArrayList<Track>(allTracks));
                if (isCurrent) {
                    int newIdx = queueIndexOf(nt.uri);
                    service.playIndex(newIdx < 0 ? 0 : newIdx, keepPos, wasPlaying);
                    service.startForegroundPlayback();
                }
            }
            adapter.notifyDataSetChanged();
            updateStatus();
            toast("已重命名为「" + newName + "」");
        } catch (SecurityException se) {
            toast("当前目录只有读取权限，请点右上角「选择目录」重新授权并允许修改");
        } catch (Throwable e) {
            String msg = e.getMessage();
            toast("重命名失败" + (msg == null ? "" : "：" + msg));
        }
    }

    private void activateCustomSort() {
        boolean changed = currentSort != Store.SORT_CUSTOM;
        if (changed) {
            currentSort = Store.SORT_CUSTOM;
            Store.saveSort(this, currentSort);
            saveCustomOrder();
            btnSort.setText(Store.sortLabel(this, currentSort));
            adapter.notifyDataSetChanged();
            updateStatus();
        }
        dragHandleVisible = true;
        adapter.notifyDataSetChanged();
        toast("按住文件名前的横线图标，上下拖动即可排序");
    }

    private void saveCustomOrder() {
        ArrayList<String> order = new ArrayList<String>();
        // 自定义顺序针对全量列表保存，搜索过滤状态下拖动/切换也不会把顺序截断
        for (Track t : allTracks) {
            order.add(t.uri);
        }
        Store.saveCustomOrder(this, order);
    }

    private void restoreExcluded() {
        Store.saveExcluded(this, new HashSet<String>());
        toast("已恢复全部排除项，正在重新扫描");
        loadActiveFolders();
    }

    private void updateStatus() {
        if (searchExpanded && !searchFilter.isEmpty()) {
            int total = 0;
            for (Track t : allTracks) {
                if (t.name != null && fuzzyMatchAny(searchFilter, t)) {
                    total++;
                }
            }
            trackCount.setText(total > 0
                    ? ("匹配 " + total + " / " + allTracks.size() + " · 「" + searchFilter + "」")
                    : ("无匹配「" + searchFilter + "」"));
            return;
        }
        if (tracks.isEmpty()) {
            trackCount.setText(R.string.no_audio);
            return;
        }
        trackCount.setText("共 " + tracks.size() + " 首 · 按" + sortLabel());
    }

    /** 重新扫描后：若正在播放，保持当前曲目与进度；否则按当前目录组合的记忆恢复。 */
    private void keepPlayingOrResume() {
        if (service == null || allTracks.isEmpty()) {
            return;
        }
        Track cur = service.getCurrentTrack();
        if (cur != null && service.isPrepared()) {
            // 正在播放：setPlaylist 已按 uri 重新定位 index，直接继续，不打断声音
            for (Track t : allTracks) {
                if (t.uri.equals(cur.uri)) {
                    return;
                }
            }
        }
        resumeLast();
    }

    private void moveTrack(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= tracks.size() || to >= tracks.size()) {
            return;
        }
        Track moved = tracks.remove(from);
        tracks.add(to, moved);
        // 同步全量列表：未过滤时是同一个位移；过滤时把可见项按新顺序填回它们原来的槽位
        if (allTracks.size() == tracks.size()) {
            Track m = allTracks.remove(from);
            allTracks.add(to, m);
        } else {
            Set<String> visible = new HashSet<String>();
            for (Track t : tracks) {
                visible.add(t.uri);
            }
            int vi = 0;
            for (int i = 0; i < allTracks.size(); i++) {
                if (visible.contains(allTracks.get(i).uri)) {
                    allTracks.set(i, tracks.get(vi++));
                }
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void autoScrollWhileDrag(int rawY) {
        int[] loc = new int[2];
        list.getLocationOnScreen(loc);
        int top = loc[1];
        int bottom = top + list.getHeight();
        int edge = dp(64);
        int delta = 0;
        if (rawY < top + edge) {
            delta = -dp(6);
        } else if (rawY > bottom - edge) {
            delta = dp(6);
        }
        if (delta != 0) {
            list.scrollListBy(delta);
            dragScrollAccum += delta;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** 安装全局崩溃日志：写到 app 外部私有目录 crash.txt，再交回系统处理器。 */
    private void installCrashLogger() {
        try {
            final Thread.UncaughtExceptionHandler prev =
                    Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread th, Throwable ex) {
                    logCrash("uncaught/" + th.getName(), ex);
                    if (prev != null) {
                        prev.uncaughtException(th, ex);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 若上次留有 crash.txt，启动时弹窗展示最后一段栈，并把文件改名避免重复弹。 */
    private void maybeShowCrashLog() {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) {
                dir = getFilesDir();
            }
            if (dir == null) {
                return;
            }
            final java.io.File f = new java.io.File(dir, "crash.txt");
            if (!f.exists() || f.length() == 0) {
                return;
            }
            String all = readSmallFile(f);
            String tail = all.length() > 2200 ? all.substring(all.length() - 2200) : all;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("上次崩溃日志")
                    .setMessage(tail)
                    .setPositiveButton("知道了", null)
                    .show();
            java.io.File bak = new java.io.File(dir, "crash_last.txt");
            if (bak.exists()) {
                bak.delete();
            }
            f.renameTo(bak);
        } catch (Throwable ignored) {
        }
    }

    private String readSmallFile(java.io.File f) {
        StringBuilder sb = new StringBuilder();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            r.close();
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /** 追加一条崩溃栈到 crash.txt（外部私有目录优先，方便导出）。 */
    private void logCrash(String where, Throwable t) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) {
                dir = getFilesDir();
            }
            if (dir == null) {
                return;
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File f = new java.io.File(dir, "crash.txt");
            java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.FileWriter(f, true));
            w.println("=== " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    Locale.CHINA).format(new java.util.Date()) + " @ " + where);
            t.printStackTrace(w);
            w.println();
            w.close();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 拖动排序

    /** 按下手柄：截一张当前行的快照浮到最上层，原行留空。 */
    private void startDrag(View row, int pos) {
        dragOrigIndex = pos;
        dragTargetIndex = pos;
        dragScrollAccum = 0;
        dragRowHeight = row.getHeight() + list.getDividerHeight();

        int w = Math.max(1, row.getWidth());
        int h = Math.max(1, row.getHeight());
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        // 浮起来的一层：先铺一层卡片底色（行本身是透明的），再画行内容
        GradientDrawable card = new GradientDrawable();
        card.setColor(cCard);
        card.setCornerRadius(dp(12));
        card.setBounds(0, 0, w, h);
        card.draw(c);
        row.draw(c);

        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        iv.setElevation(dp(10));
        int[] rowLoc = new int[2];
        int[] layerLoc = new int[2];
        row.getLocationInWindow(rowLoc);
        dragLayer.getLocationInWindow(layerLoc);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = rowLoc[0] - layerLoc[0];
        lp.topMargin = rowLoc[1] - layerLoc[1];
        iv.setLayoutParams(lp);
        iv.setScaleX(0.97f);
        iv.setScaleY(0.97f);
        dragLayer.addView(iv);
        iv.animate().scaleX(1.04f).scaleY(1.04f).setDuration(150)
                .setInterpolator(new OvershootInterpolator(1.4f)).start();

        dragFloat = iv;
        row.setVisibility(View.INVISIBLE);
    }

    /** 被拖行的位置变化时，让夹在中间的行弹性让位/回位。 */
    private void applyGapShift() {
        int first = list.getFirstVisiblePosition();
        int shift;
        if (dragTargetIndex > dragOrigIndex) {
            shift = -dragRowHeight;
        } else if (dragTargetIndex < dragOrigIndex) {
            shift = dragRowHeight;
        } else {
            shift = 0;
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            int p = first + i;
            float target = 0f;
            if (shift != 0) {
                if (dragTargetIndex > dragOrigIndex) {
                    target = (p > dragOrigIndex && p <= dragTargetIndex) ? shift : 0f;
                } else {
                    target = (p >= dragTargetIndex && p < dragOrigIndex) ? shift : 0f;
                }
            }
            View child = list.getChildAt(i);
            if (p == dragOrigIndex) {
                continue; // 被拖走的行本身不参与让位
            }
            child.animate().translationY(target).setDuration(200)
                    .setInterpolator(new OvershootInterpolator(0.9f)).start();
        }
    }

    /** 结束拖拽：落位、保存顺序、浮层收回。 */
    private void endDrag(boolean commit) {
        if (dragOrigIndex < 0) {
            return;
        }
        final int from = dragOrigIndex;
        final int to = dragTargetIndex;
        dragOrigIndex = -1;
        dragTargetIndex = -1;

        // 先掐掉让位动画，避免落位后行还在弹
        for (int i = 0; i < list.getChildCount(); i++) {
            list.getChildAt(i).animate().cancel();
        }
        if (commit && to >= 0 && to != from) {
            moveTrack(from, to);
        }
        adapter.notifyDataSetChanged();
        saveCustomOrder();
        dragHandleVisible = false; // 排序完成，手柄自动消失
        if (service != null) {
            service.setPlaylist(new ArrayList<Track>(allTracks));
        }
        updateStatus();

        final ImageView iv = dragFloat;
        dragFloat = null;
        if (iv != null) {
            iv.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(140)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            dragLayer.removeView(iv);
                        }
                    }).start();
        }
    }

    /** 拖拽手柄触摸：浮层跟手，越界自动滚动，位置落定后保存。 */
    private final View.OnTouchListener dragTouch = new View.OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int pos = list.getPositionForView(v);
                    if (pos < 0 || pos >= tracks.size() || dragOrigIndex >= 0) {
                        return false;
                    }
                    dragDownRawY = e.getRawY();
                    startDrag((View) v.getParent(), pos);
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragOrigIndex < 0 || dragFloat == null) {
                        return false;
                    }
                    int rawY = (int) e.getRawY();
                    dragFloat.setTranslationY(rawY - dragDownRawY - dragScrollAccum);

                    autoScrollWhileDrag(rawY);

                    int[] loc = new int[2];
                    list.getLocationOnScreen(loc);
                    int to = list.pointToPosition((int) e.getRawX() - loc[0],
                            rawY - loc[1]);
                    if (to >= 0 && to < tracks.size() && to != dragTargetIndex) {
                        dragTargetIndex = to;
                        applyGapShift();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (dragOrigIndex >= 0) {
                        endDrag(true);
                    }
                    return true;
                }
            }
            return false;
        }
    };
    // ---------------------------------------------------------------- 状态刷新 / 小工具

    /** 让已播放时间与总时长的第一个冒号在水平方向对齐（按各自冒号前文字宽度补 padding）。 */
    private void alignTimeColons() {
        if (timePos == null || timeDur == null) return;
        String s1 = timePos.getText().toString();
        String s2 = timeDur.getText().toString();
        int i1 = s1.indexOf(':');
        int i2 = s2.indexOf(':');
        if (i1 < 0 || i2 < 0) return;
        android.graphics.Paint p = timePos.getPaint();
        float w1 = p.measureText(s1, 0, i1);
        float w2 = p.measureText(s2, 0, i2);
        float max = Math.max(w1, w2);
        int base = dp(5);
        int pad1 = base + Math.round(max - w1);
        int pad2 = base + Math.round(max - w2);
        if (pad1 != lastTimePad1 || pad2 != lastTimePad2) {
            lastTimePad1 = pad1;
            lastTimePad2 = pad2;
            timePos.setPadding(pad1, timePos.getPaddingTop(), base, timePos.getPaddingBottom());
            timeDur.setPadding(pad2, timeDur.getPaddingTop(), base, timeDur.getPaddingBottom());
        }
    }

    private void refreshUi() {
        if (service == null) {
            return;
        }
        String err = service.consumeError();
        if (err != null) {
            // 播放失败以前完全静默，用户只看到"点了没反应"
            toast(err);
        }
        boolean playing = service.isPlaying();
        int dur = service.getDurationMs();
        int pos = service.getPositionMs();

        timeDur.setText(formatTime(dur));
        if (!userSeeking) {
            seek.setProgress(dur > 0 ? (int) (1000L * pos / dur) : 0);
            timePos.setText(formatTime(pos));
        }
        alignTimeColons();
        btnPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        btnPlay.setColorFilter(textColorForControls());

        if (nowTitle != null) {
            Track cur = service.getCurrentTrack();
            String title = cur == null ? "未在播放" : cur.name;
            if (!title.contentEquals(nowTitle.getText())) {
                nowTitle.setText(title);
            }
            nowTitle.setTextColor(cur == null ? cText2 : cText1);
        }

        int idx = visibleIndexOf(service.getCurrentTrack() == null
                ? null : service.getCurrentTrack().uri);
        if (idx != highlighted && dragOrigIndex < 0) {
            highlighted = idx;
            adapter.notifyDataSetChanged();
            if (idx >= 0 && idx < tracks.size()) {
                list.setSelectionFromTop(idx, dp(8));
            }
        }
    }

    /** 底栏文件名双击判定时间戳。 */
    private long lastTitleClickTime = 0;

    private void jumpToNowPlaying() {
        if (service == null) {
            return;
        }
        Track cur = service.getCurrentTrack();
        if (cur == null) {
            toast("当前没有在播放的文件");
            return;
        }
        int idx = -1;
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).uri.equals(cur.uri)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            toast("该文件不在当前列表中");
            return;
        }
        list.setSelectionFromTop(idx, dp(8));
    }

    private int textColorForControls() {
        return cText1;
    }

    private String formatTime(int ms) {
        if (ms < 0) {
            ms = 0;
        }
        int total = ms / 1000;
        int h = total / 3600;
        int m = (total % 3600) / 60;
        int s = total % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private String formatSpeed(float s) {
        if (Math.abs(s - Math.round(s)) < 0.01f) {
            return Math.round(s) + ".0x";
        }
        return String.format(Locale.US, "%.1fx", s);
    }

    private int speedIndex(float speed) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) {
                return i;
            }
        }
        return 1;
    }

    private class TrackAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return tracks.size();
        }

        @Override
        public Object getItem(int position) {
            return tracks.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = getLayoutInflater().inflate(R.layout.item_track, parent, false);
            }
            Track t = tracks.get(position);
            ImageView handle = (ImageView) v.findViewById(R.id.item_drag);
            boolean showHandle = currentSort == Store.SORT_CUSTOM && dragHandleVisible;
            handle.setVisibility(showHandle ? View.VISIBLE : View.GONE);
            if (showHandle) {
                handle.setOnTouchListener(dragTouch);
            } else {
                handle.setOnTouchListener(null);
            }
            ((TextView) v.findViewById(R.id.item_index)).setText(String.valueOf(position + 1));
            ((TextView) v.findViewById(R.id.item_name)).setText(t.name);
            TextView folderView = (TextView) v.findViewById(R.id.item_folder);
            boolean hasFolder = t.folder != null && !t.folder.isEmpty();
            folderView.setText(hasFolder ? t.folder : "");
            folderView.setVisibility(hasFolder ? View.VISIBLE : View.GONE);
            v.setTranslationY(0f);
            v.setVisibility(dragOrigIndex == position ? View.INVISIBLE : View.VISIBLE);
            // 用 uri 比较当前曲目：过滤/排序后下标会错位
            Track cur = service == null ? null : service.getCurrentTrack();
            boolean active = cur != null && cur.uri.equals(t.uri);
            int text1 = cText1;
            int text2 = cText2;
            int accent = cAccent;
            int accentSoft = cAccentSoft;
            int rowBg = isDark ? 0x00000000 : 0x00FFFFFF;
            v.setBackgroundColor(active ? accentSoft : rowBg);
            ((TextView) v.findViewById(R.id.item_index)).setTextColor(active ? accent : text2);
            ((TextView) v.findViewById(R.id.item_name)).setTextColor(text1);
            ((TextView) v.findViewById(R.id.item_folder)).setTextColor(text2);
            handle.setColorFilter(text2);
            return v;
        }
    }
}
