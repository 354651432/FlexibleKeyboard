package com.ai.flexibleKeyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.Random;

/**
 * 光标处的爆裂粒子层：参考 Atom 编辑器 activate-power-mode 的输入火花，
 * 每上一次屏就从光标底部往外喷一小簇方粒，带初速、重力、阻尼和透明度衰减。
 *
 * <p>本身没有背景、不吃触摸，由输入法用一个透明 PopupWindow 贴在光标位置显示。
 */
final class ParticleBurstView extends View {

    private static final class Particle {
        float x, y, vx, vy;
        float life, maxLife;
        float size;      // dp
        int color;
    }

    /** 粒子总数上限，防止连打时堆积把主线程拖慢 */
    private static final int MAX_PARTICLES = 240;
    /** 单帧步长上限，掉帧后不让粒子瞬移 */
    private static final float MAX_STEP_SEC = 0.05f;

    /** 从白热到暗红，和 Atom 的火花配色一致 */
    private static final int[] COLORS = {
            0xFFFFF8E1, 0xFFFFE082, 0xFFFFB300, 0xFFFF7043, 0xFFE53935
    };

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 粒子之间用加法混合叠起来，才有火星糊在一起发亮的感觉，而不是一层层发灰 */
    private final android.graphics.PorterDuffXfermode mAddMode =
            new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD);
    private final ArrayList<Particle> mParticles = new ArrayList<>(MAX_PARTICLES);
    private final Random mRandom = new Random();
    private final RectF mRect = new RectF();
    private final float mDensity;

    /** 光晕画笔：径向渐变，避免半透明方块糊成脏块 */
    private final Paint mGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final java.util.HashMap<Integer, android.graphics.RadialGradient> mGlowCache =
            new java.util.HashMap<>();
    private float mGlowRadiusPx;

    private long mLastFrameMs = 0L;
    /** 粒子散尽后回调一次，让外层的窗口收起来 */
    private Runnable mOnSettled;

    // ---- 光标移动动效：光点从旧位置滑到新位置，带一段渐隐拖尾 ----
    private boolean mGlideActive = false;
    private long mGlideStartMs = 0L;
    private float mGlideFromX, mGlideFromY, mGlideToX, mGlideToY;
    /** 滑行时长：太长会显得拖沓，0.16s 刚好「看得见又不挡事」 */
    private static final float GLIDE_SEC = 0.16f;

    ParticleBurstView(Context ctx) {
        super(ctx);
        mDensity = getResources().getDisplayMetrics().density;
        mGlowRadiusPx = dp(9f);
        mPaint.setStyle(Paint.Style.FILL);
        mGlowPaint.setStyle(Paint.Style.FILL);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        setBackgroundColor(0x00000000);
    }

    /** 把颜色往白色混，k 越大越白 */
    private static int blendWhite(int color, float k) {
        int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF;
        r = (int) (r + (255 - r) * k);
        g = (int) (g + (255 - g) * k);
        b = (int) (b + (255 - b) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 每个颜色一条径向渐变：中心实色、边缘全透明，画出来是柔和的一团光 */
    private android.graphics.Shader glowShader(int color) {
        android.graphics.RadialGradient g = mGlowCache.get(color);
        if (g == null) {
            int solid = (color & 0x00FFFFFF) | 0xFF000000;
            int clear = color & 0x00FFFFFF;
            g = new android.graphics.RadialGradient(0f, 0f, mGlowRadiusPx,
                    new int[]{solid, (color & 0x00FFFFFF) | 0x50000000, clear},
                    new float[]{0f, 0.35f, 1f},
                    android.graphics.Shader.TileMode.CLAMP);
            mGlowCache.put(color, g);
        }
        return g;
    }

    void setOnSettled(Runnable r) {
        mOnSettled = r;
    }

    /** 从 (ox, oy) 处喷出一簇粒子，坐标为 View 内坐标 */
    void burst(float ox, float oy, int count) {
        for (int i = 0; i < count; i++) {
            Particle p = new Particle();
            // 主要向上喷，左右各偏 45°
            double angle = -Math.PI / 2 + (mRandom.nextFloat() - 0.5f) * 1.55;
            float speed = dp(150f + mRandom.nextFloat() * 380f);
            p.x = ox + (mRandom.nextFloat() - 0.5f) * dp(10f);
            p.y = oy + (mRandom.nextFloat() - 0.5f) * dp(8f);
            p.vx = (float) Math.cos(angle) * speed;
            p.vy = (float) Math.sin(angle) * speed;
            p.maxLife = 0.34f + mRandom.nextFloat() * 0.42f;
            p.life = p.maxLife;
            p.size = 1.6f + mRandom.nextFloat() * 3.2f;
            p.color = COLORS[mRandom.nextInt(COLORS.length)];
            mParticles.add(p);
        }
        while (mParticles.size() > MAX_PARTICLES) {
            mParticles.remove(0);
        }
        mLastFrameMs = 0L;
        postInvalidateOnAnimation();
    }

    boolean isAlive() {
        return !mParticles.isEmpty() || mGlideActive;
    }

    /**
     * 光标从 (fx, fy) 移到 (tx, ty)：画一颗光点沿着这条线滑过去，
     * 后面拖一条渐隐的尾巴，到达终点时再喷一小簇火花。
     * 坐标都是 View 内坐标。
     */
    void glide(float fx, float fy, float tx, float ty) {
        mGlideFromX = fx;
        mGlideFromY = fy;
        mGlideToX = tx;
        mGlideToY = ty;
        mGlideActive = true;
        mGlideStartMs = 0L;
        mLastFrameMs = 0L;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long now = System.nanoTime() / 1000000L;
        float dt = mLastFrameMs == 0L ? 0.016f : (now - mLastFrameMs) / 1000f;
        mLastFrameMs = now;
        if (dt > MAX_STEP_SEC) {
            dt = MAX_STEP_SEC;
        }

        // 先推进物理，再统一绘制，避免同帧里新旧位置混着画
        for (int i = mParticles.size() - 1; i >= 0; i--) {
            Particle p = mParticles.get(i);
            p.life -= dt;
            if (p.life <= 0f) {
                mParticles.remove(i);
                continue;
            }
            // 重力 + 空气阻力：Atom 的火花是往上蹿再散开的
            p.vy += dp(900f) * dt;
            float drag = (float) Math.pow(0.02f, dt);
            p.vx *= drag;
            p.vy *= drag;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
        }

        // 加法混合：火星叠在一起会发亮，接近 Atom 那层火光
        mPaint.setXfermode(mAddMode);
        mGlowPaint.setXfermode(mAddMode);

        for (int i = 0; i < mParticles.size(); i++) {
            Particle p = mParticles.get(i);
            float t = p.life / p.maxLife;          // 1 → 0
            int alpha = (int) (255f * t * t);
            if (alpha <= 2) {
                continue;
            }
            float s = dp(p.size * (0.35f + 0.65f * t));

            // 光晕：径向渐变的一团暖光，粒子变大初期最亮
            mGlowPaint.setShader(glowShader(p.color));
            mGlowPaint.setAlpha((int) (alpha * 0.34f));
            float k = 0.55f + 0.55f * t;
            canvas.save();
            canvas.translate(p.x, p.y);
            canvas.scale(k, k);
            canvas.drawCircle(0f, 0f, mGlowRadiusPx, mGlowPaint);
            canvas.restore();

            // 核心亮点：越新鲜越接近白热
            mPaint.setColor(blendWhite(p.color, 0.30f + 0.45f * t));
            mPaint.setAlpha(alpha);
            canvas.drawCircle(p.x, p.y, Math.max(1f, s * 0.6f), mPaint);
        }

        mPaint.setXfermode(null);
        mGlowPaint.setXfermode(null);

        if (mGlideActive) {
            drawGlide(canvas, now);
        }

        if (!mParticles.isEmpty() || mGlideActive) {
            postInvalidateOnAnimation();
        } else {
            mLastFrameMs = 0L;
            // 散尽后收起窗口，别让透明 PopupWindow 一直挂在光标上
            if (mOnSettled != null) {
                mOnSettled.run();
            }
        }
    }

    private float dp(float v) {
        return v * mDensity;
    }

    /**
     * 画拖尾光点：头沿着 from→to 缓出滑动，尾巴是头后面一串逐渐变小变淡的点。
     * 到达终点后转成一次小喷发，视觉上「落点有火花」。
     */
    private void drawGlide(Canvas canvas, long now) {
        if (mGlideStartMs == 0L) {
            mGlideStartMs = now;
        }
        float t = (now - mGlideStartMs) / 1000f / GLIDE_SEC;
        if (t < 0f) {
            t = 0f;
        }
        if (t > 1f) {
            t = 1f;
        }
        // 缓出：起步快、临近终点减速，看起来像「落」在光标上
        float e = 1f - (1f - t) * (1f - t) * (1f - t);
        float hx = mGlideFromX + (mGlideToX - mGlideFromX) * e;
        float hy = mGlideFromY + (mGlideToY - mGlideFromY) * e;

        mPaint.setXfermode(mAddMode);
        mGlowPaint.setXfermode(mAddMode);

        // 尾巴：沿「头 → 起点」方向取样，越靠后越淡越小
        int tail = 9;
        for (int i = tail; i >= 1; i--) {
            float k = i / (float) tail;                 // 1 = 起点方向最远
            float back = 1f - k;                        // 靠近头的比例
            float px = hx + (mGlideFromX - hx) * k * 0.55f;
            float py = hy + (mGlideFromY - hy) * k * 0.55f;
            int alpha = (int) (150f * (1f - k) * (1f - k));
            if (alpha <= 3) {
                continue;
            }
            mGlowPaint.setShader(glowShader(0xFFFFB300));
            mGlowPaint.setAlpha((int) (alpha * 0.45f));
            canvas.drawCircle(px, py, mGlowRadiusPx * (0.5f + 0.5f * back), mGlowPaint);
            mPaint.setColor(blendWhite(0xFFFFC107, 0.35f + 0.4f * back));
            mPaint.setAlpha(alpha);
            canvas.drawCircle(px, py, dp(1.4f + 1.6f * back), mPaint);
        }

        // 头：一颗白热的小亮点 + 一团光晕
        float headAlpha = t >= 1f ? 0.55f : 1f;
        mGlowPaint.setShader(glowShader(0xFFFFE082));
        mGlowPaint.setAlpha((int) (210f * headAlpha));
        canvas.drawCircle(hx, hy, mGlowRadiusPx * 1.15f, mGlowPaint);
        mPaint.setColor(0xFFFFFDF5);
        mPaint.setAlpha((int) (235f * headAlpha));
        canvas.drawCircle(hx, hy, dp(2.1f), mPaint);

        mPaint.setXfermode(null);
        mGlowPaint.setXfermode(null);

        if (t >= 1f) {
            mGlideActive = false;
            // 落点喷一小簇，和「上屏火花」同一套粒子
            burst(mGlideToX, mGlideToY, 10);
        }
    }
}