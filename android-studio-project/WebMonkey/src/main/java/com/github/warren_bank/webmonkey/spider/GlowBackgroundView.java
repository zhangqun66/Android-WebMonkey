package com.github.warren_bank.webmonkey.spider;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * GlowBackgroundView：第 6 期流光背景（第 11 期加漂移）。
 *
 * 照网页版 Canvas 流光背景的意思：底色 + 2~5 个柔和光斑（radial gradient）。
 * running=true 的主题（除 purewhite / oled 外的 9 款）光斑缓慢漂移：
 * 20 秒一个来回，光斑中心在原位置 ±0.03 范围内正弦漂移，invalidate 重画；
 * 动画只在 view attached 时跑，detached 时停；running=false 的主题保持静态。
 * 光斑位置/颜色取当前主题的 spots；没有光斑的主题（oled / purewhite）就只画底色。
 * 光斑中心 alpha 很低（约 0x2E），边缘淡到透明。
 */
public class GlowBackgroundView extends View {

    private SpiderTheme theme;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator animator;
    private float phase = 0f;

    public GlowBackgroundView(Context context) {
        super(context);
    }

    public GlowBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setTheme(SpiderTheme theme) {
        this.theme = theme;
        stopDrift();
        if (isAttachedToWindow()) startDrift();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startDrift();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopDrift();
        super.onDetachedFromWindow();
    }

    /** running 主题才启动漂移动画；启动失败就保持静态，绝不崩。 */
    private void startDrift() {
        if (theme == null || !theme.running || theme.spotColor == null
                || theme.spotColor.length == 0 || animator != null) return;
        try {
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(20000);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setRepeatMode(ValueAnimator.RESTART);
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    Object v = animation.getAnimatedValue();
                    if (v instanceof Float) phase = ((Float) v).floatValue();
                    invalidate();
                }
            });
            animator.start();
        } catch (Throwable ignored) {
            animator = null;
        }
    }

    private void stopDrift() {
        if (animator != null) {
            try {
                animator.cancel();
            } catch (Throwable ignored) {
            }
            animator = null;
        }
        phase = 0f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int bg = theme == null ? 0xFF080808 : theme.bg;
        canvas.drawColor(bg);
        if (theme == null || theme.spotColor == null || theme.spotColor.length == 0) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float minSide = Math.min(w, h);
        int n = Math.min(theme.spotColor.length,
                Math.min(theme.spotX.length, Math.min(theme.spotY.length, theme.spotR.length)));
        // 漂移：20 秒一个来回，中心在原位置 ±0.03 内正弦摆动（每点相位错开）。
        double t = phase * Math.PI * 2.0;
        for (int i = 0; i < n; i++) {
            float dx = 0f;
            float dy = 0f;
            if (animator != null) {
                dx = (float) (Math.sin(t + i * 1.3) * 0.03);
                dy = (float) (Math.cos(t * 0.8 + i * 1.7) * 0.03);
            }
            float cx = (theme.spotX[i] + dx) * w;
            float cy = (theme.spotY[i] + dy) * h;
            float r = theme.spotR[i] * minSide;
            if (r <= 0) continue;
            int rgb = theme.spotColor[i] & 0x00FFFFFF;
            int center = 0x2E000000 | rgb;
            int edge = 0x00000000 | rgb;
            RadialGradient g = new RadialGradient(cx, cy, r,
                    new int[] { center, edge }, new float[] { 0f, 1f },
                    Shader.TileMode.CLAMP);
            paint.setShader(g);
            canvas.drawCircle(cx, cy, r, paint);
        }
        paint.setShader(null);
    }
}
