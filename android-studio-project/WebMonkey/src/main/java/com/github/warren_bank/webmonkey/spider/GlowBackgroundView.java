package com.github.warren_bank.webmonkey.spider;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * GlowBackgroundView：第 6 期流光背景（静态）。
 *
 * 照网页版 Canvas 流光背景的意思：底色 + 2~3 个柔和光斑（radial gradient）。
 * 不做动画（网页版 running 标志的动画这里不要，省电也省事）。
 * 光斑位置/颜色取当前主题的 spots；没有光斑的主题（oled / purewhite）就只画底色。
 * 光斑中心 alpha 很低（约 0x2E），边缘淡到透明。
 */
public class GlowBackgroundView extends View {

    private SpiderTheme theme;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public GlowBackgroundView(Context context) {
        super(context);
    }

    public GlowBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setTheme(SpiderTheme theme) {
        this.theme = theme;
        invalidate();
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
        for (int i = 0; i < n; i++) {
            float cx = theme.spotX[i] * w;
            float cy = theme.spotY[i] * h;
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
