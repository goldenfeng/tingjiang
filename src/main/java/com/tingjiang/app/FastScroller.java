package com.tingjiang.app.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.ListView;

/**
 * 列表右缘的快速定位条。
 * 平时只是一条很淡的轨道；在轨道上按住约 0.3 秒，激活「快速拖动」：
 * 出现紫色滑块，上下拖动即可把列表直接跳到对应位置，并显示「当前序号 / 总数」。
 * 未激活时的纵向移动照常当作列表滚动，不影响边缘手势；轻点则转发成列表项的点击。
 */
public class FastScroller extends View {

    private static final long ACTIVATE_DELAY = 300L;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ListView list;

    private boolean isDark = true;
    private boolean active;
    /** 本轮按下是否已经发生过普通滚动（发生过就不再把抬起当作点击）。 */
    private boolean dragged;
    private float downY;
    private float lastY;

    private final Runnable activate = new Runnable() {
        @Override
        public void run() {
            if (list == null || !canScroll()) {
                return;
            }
            active = true;
            try {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {
            }
            applyAt(downY);
            invalidate();
        }
    };

    public FastScroller(Context context) {
        super(context);
        init();
    }

    public FastScroller(Context context, android.util.AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public FastScroller(Context context, android.util.AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        trackPaint.setColor(0x338E8E93);
        thumbPaint.setColor(0xFF9E9BFF);
        bubblePaint.setColor(0xE61C1C1E);
        textPaint.setColor(0xFFF2F2F7);
        textPaint.setTextSize(dp(11));
        textPaint.setTextAlign(Paint.Align.CENTER);
        setDark(true);
    }

    /** 随主题切换：浅色下轨道更实、滑块用深紫、气泡反白。 */
    public void setDark(boolean dark) {
        isDark = dark;
        trackPaint.setColor(dark ? 0x338E8E93 : 0x26000000);
        thumbPaint.setColor(dark ? 0xFF9E9BFF : 0xFF5E5CE6);
        bubblePaint.setColor(dark ? 0xE61C1C1E : 0xF5F7F7FA);
        textPaint.setColor(dark ? 0xFFF2F2F7 : 0xFF1B1B20);
        invalidate();
    }

    public void setList(final ListView lv) {
        list = lv;
        if (lv == null) {
            return;
        }
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem,
                                 int visibleItemCount, int totalItemCount) {
                if (!active) {
                    invalidate();
                }
            }
        });
        lv.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                invalidate();
            }
        });
    }

    // ---------------------------------------------------------------- 触摸

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (list == null) {
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = lastY = ev.getY();
                dragged = false;
                if (!canScroll()) {
                    // 列表不足一屏：不占用这块区域的触摸
                    return false;
                }
                handler.postDelayed(activate, ACTIVATE_DELAY);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (active) {
                    applyAt(ev.getY());
                    return true;
                }
                float dy = ev.getY() - downY;
                if (Math.abs(dy) > dp(6)) {
                    // 没等到长按就滑动了：按普通滚动处理
                    dragged = true;
                    handler.removeCallbacks(activate);
                    int delta = (int) (lastY - ev.getY());
                    if (delta != 0) {
                        lastY = ev.getY();
                        list.scrollListBy(delta);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(activate);
                if (active) {
                    deactivate();
                } else if (!dragged && Math.abs(ev.getY() - downY) <= dp(6)) {
                    forwardClick(ev.getY());
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(activate);
                if (active) {
                    deactivate();
                }
                return true;
            default:
                return true;
        }
    }

    private void deactivate() {
        active = false;
        invalidate();
    }

    /** 轻点未激活时：把点击转发给该位置对应的列表项，边缘区域也能正常打开曲目。 */
    private void forwardClick(float y) {
        try {
            int first = list.getFirstVisiblePosition();
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (child == null) {
                    continue;
                }
                if (y >= child.getTop() && y <= child.getBottom()) {
                    int pos = first + i;
                    long id = list.getAdapter() == null ? pos : list.getAdapter().getItemId(pos);
                    list.performItemClick(child, pos, id);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 位置映射

    private boolean canScroll() {
        if (list == null || list.getAdapter() == null) {
            return false;
        }
        int total = list.getCount();
        int visible = list.getLastVisiblePosition() - list.getFirstVisiblePosition() + 1;
        return total > visible && visible > 0;
    }

    private float trackTop() {
        return dp(8);
    }

    private float trackBottom() {
        return Math.max(trackTop() + dp(24), getHeight() - dp(8));
    }

    private float fractionAt(float y) {
        float top = trackTop();
        float h = trackBottom() - top;
        if (h <= 0) {
            return 0f;
        }
        float f = (y - top) / h;
        return f < 0f ? 0f : (f > 1f ? 1f : f);
    }

    private int maxFirst() {
        int total = list.getCount();
        int visible = list.getLastVisiblePosition() - list.getFirstVisiblePosition() + 1;
        return Math.max(0, total - Math.max(1, visible));
    }

    /** 按触点位置把列表跳到对应项。 */
    private void applyAt(float y) {
        float f = fractionAt(y);
        int target = Math.round(f * maxFirst());
        try {
            list.setSelectionFromTop(target, 0);
        } catch (Throwable ignored) {
        }
        lastY = y;
        invalidate();
    }

    // ---------------------------------------------------------------- 绘制

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (list == null || !canScroll()) {
            return;
        }
        float w = getWidth();
        float top = trackTop();
        float bottom = trackBottom();
        float h = bottom - top;
        float cx = w - dp(7);

        // 轨道：一条很淡的细线
        trackPaint.setColor(active ? 0x4D8E8E93 : 0x298E8E93);
        RectF track = new RectF(cx - dp(1.5f), top, cx + dp(1.5f), bottom);
        canvas.drawRoundRect(track, dp(1.5f), dp(1.5f), trackPaint);

        int total = Math.max(1, list.getCount());
        int first = list.getFirstVisiblePosition();
        int visible = Math.max(1, list.getLastVisiblePosition() - first + 1);
        float ratio = Math.min(1f, visible / (float) total);
        float thumbH = Math.max(dp(34), h * ratio);
        float maxFirst = Math.max(1, maxFirst());
        float p = Math.min(1f, Math.max(0f, first / maxFirst));
        float thumbTop = top + p * (h - thumbH);

        // 未激活：极淡的细滑块提示；激活后：紫色粗滑块
        thumbPaint.setColor(active ? 0xFF9E9BFF : 0x668E8E93);
        float tw = active ? dp(3.5f) : dp(2f);
        RectF thumb = new RectF(cx - tw, thumbTop, cx + tw, thumbTop + thumbH);
        canvas.drawRoundRect(thumb, tw, tw, thumbPaint);

        if (active) {
            drawBubble(canvas, cx, thumbTop + thumbH / 2f, first + 1, total);
        }
    }

    /** 激活时在滑块左侧显示「当前序号 / 总数」。 */
    private void drawBubble(Canvas canvas, float cx, float cy, int index, int total) {
        String txt = index + " / " + total;
        float tw = textPaint.measureText(txt);
        float padH = dp(8);
        float padV = dp(5);
        float bw = tw + padH * 2;
        float bh = dp(11) + padV * 2;
        float right = cx - dp(9);
        float left = right - bw;
        float t = cy - bh / 2f;
        float b = cy + bh / 2f;
        if (left < dp(2)) {
            left = dp(2);
            right = left + bw;
        }
        RectF rect = new RectF(left, t, right, b);
        canvas.drawRoundRect(rect, dp(7), dp(7), bubblePaint);
        canvas.drawText(txt, (left + right) / 2f, cy + dp(4), textPaint);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
