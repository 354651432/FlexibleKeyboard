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

    // ---- 光标移动动效：光标「化成雷」，往移动方向流散消失，再从终点倒放聚回 ----
    private boolean mGlideActive = false;
    private long mGlideStartMs = 0L;
    private float mGlideFromX, mGlideFromY, mGlideToX, mGlideToY;
    private float mGlideDist;                 // 本次位移长度（px）
    private float mGlideDir = 1f;             // 电弧铺开方向（+1 向右 / -1 向左）

    /** 动效参数（设置项，每次触发前由输入法推过来） */
    private boolean mGlideOn = true;
    private float mGlideVert = 0.55f;         // 纵向张开系数
    private float mGlideAmp = 1f;             // 整体强度系数
    private int mGlideDurMs = 760;            // 总时长
    private int mGlideThreads = 8;            // 电丝数量
    private int mGlideMinChars = 2;           // 位移不超过这么多字符宽就不播
    private float mGlideCharW = 48f;          // 一个汉字的宽度（px）

    /** 电丝采样段数 */
    private static final int G_STEPS = 24;
    /** 时间线：0~DRAIN 消散，DRAIN~GAP 空拍，之后倒放重现 */
    private static final float G_DRAIN = 0.44f;
    private static final float G_GAP = 0.52f;

    /** 一条电丝的一次性形状：每帧复用，只有整体进度在变 */
    private static final class Strand {
        float y0;                 // 起点相对光标底部的纵向偏移
        float span;               // 横向流淌长度
        float bright;             // 亮度系数
        float delay;              // 抽取延迟
        final float[] dy = new float[G_STEPS + 1];
        final float[] dx = new float[G_STEPS + 1];   // 横向步长（归一化 0~1），不等距才有尖锐感
        final float[] wid = new float[G_STEPS + 1];
        final boolean[] gap = new boolean[G_STEPS + 1];
        float forkAt, forkLen;    // 分叉位置（0~1）与长度
        boolean trunk;            // 是否主通道（更亮更粗、连续不断）
        final float[] forkDy = new float[6];
    }

    private final ArrayList<Strand> mStrands = new ArrayList<>(16);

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

    /** 光标化雷是否正在播（在播期间不要插打字火花，否则窗口会缩回一截） */
    boolean isGlideRunning() {
        return mGlideActive;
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
     * 把设置里的动效参数推过来。输入法每次触发前调用一次，改完设置立刻生效。
     *
     * @param on        总开关
     * @param vertPct   纵向张开（0-130，100 = 基准）
     * @param ampPct    整体强度（40-180，100 = 基准）
     * @param durMs     总时长（毫秒）
     * @param threads   电丝数量
     * @param minChars  位移不超过这么多字符宽就不播
     * @param charW     一个汉字的宽度（px），用来把像素距离换算成字符数
     */
    void applyGlideSettings(boolean on, int vertPct, int ampPct, int durMs,
                            int threads, int minChars, float charW) {
        mGlideOn = on;
        mGlideVert = Math.max(0, Math.min(130, vertPct)) / 100f;
        mGlideAmp = Math.max(40, Math.min(180, ampPct)) / 100f;
        mGlideDurMs = Math.max(380, Math.min(1400, durMs));
        mGlideThreads = Math.max(2, Math.min(16, threads));
        mGlideMinChars = Math.max(0, Math.min(8, minChars));
        mGlideCharW = charW > 8f ? charW : 48f;
    }

    /** 位移是否小到不值得播动效（两个字符及以内默认不播） */
    boolean isGlideWorth(float fromX, float fromY, float toX, float toY) {
        if (!mGlideOn) {
            return false;
        }
        float d = (float) Math.hypot(toX - fromX, toY - fromY);
        return d > mGlideMinChars * mGlideCharW;
    }

    /**
     * 光标从 (fx, fy) 移到 (tx, ty):
     * ① 光标竖条被抽成几缕电，朝移动方向断续跳出、越远越淡直到消失；
     * ② 短暂空拍；
     * ③ 同一组电在终点倒放——从远端往回收，最后聚成新的光标竖条。
     * 坐标都是 View 内坐标。
     */
    void glide(float fx, float fy, float tx, float ty) {
        mGlideFromX = fx;
        mGlideFromY = fy;
        mGlideToX = tx;
        mGlideToY = ty;
        mGlideDist = (float) Math.hypot(tx - fx, ty - fy);
        // 电弧永远朝着光标移动的方向铺开：正向从旧位置流出，倒放从新位置的远端收回
        mGlideDir = (tx >= fx) ? 1f : -1f;
        buildStrands();
        mGlideActive = true;
        mGlideStartMs = 0L;
        mLastFrameMs = 0L;
        postInvalidateOnAnimation();
    }

    /**
     * 每次触发重新掷一遍形状：丝的起点、横向长度、亮度、延迟、折点、断缝、粗细、分叉全换，
     * 所以不会两次长得一样；正向消散与倒放重现共用这一套，两段是严格互逆的。
     */
    private void buildStrands() {
        mStrands.clear();
        float vs = mGlideVert;
        float ds = distanceScale(mGlideDist, mGlideCharW);
        int n = Math.max(3, Math.round(mGlideThreads * (0.45f + 0.55f * ds)));
        int steps = G_STEPS;
        float cap = 22f * vs;

        for (int i = 0; i < n; i++) {
            Strand s = new Strand();
            float f = n == 1 ? 0.5f : i / (float) (n - 1);
            // 前两根当主通道：更长、更亮、不断缝，其余是细枝
            boolean trunk = i < 2;
            s.trunk = trunk;
            // 起点沿光标高度浅浅分布
            s.y0 = (f - 0.5f) * mGlideCharW * (0.9f + 0.25f * mRandom.nextFloat()) * vs;
            if (trunk) {
                s.y0 *= 0.45f;
            }
            // 横向长度：按位移铺开，长位移拖得远、短位移自然短
            s.span = mGlideDist * (0.35f + 0.65f * mRandom.nextFloat());
            if (trunk) {
                s.span = mGlideDist * (0.85f + 0.15f * mRandom.nextFloat());
            }
            s.bright = (0.75f + 0.5f * mRandom.nextFloat()) * (0.45f + 0.55f * ds);
            if (trunk) {
                s.bright = 1f;
            }
            s.delay = trunk ? 0f : mRandom.nextFloat() * 0.16f;

            // 尖锐折线：每 2~5 步换一次方向，步长随机，整体有上限
            float y = 0f, dirY = 0f;
            int run = 0, runLen = 2 + mRandom.nextInt(3);
            for (int j = 0; j <= steps; j++) {
                if (run >= runLen) {
                    run = 0;
                    runLen = 2 + mRandom.nextInt(4);
                    dirY = (mRandom.nextBoolean() ? -1f : 1f)
                            * (0.7f + 2.8f * mRandom.nextFloat() * mRandom.nextFloat()) * vs;
                }
                y += dirY;
                run++;
                if (y > cap) {
                    y = cap;
                } else if (y < -cap) {
                    y = -cap;
                }
                s.dy[j] = y;
                s.gap[j] = !trunk && mRandom.nextFloat() < 0.11f;
                float w = 0.85f + 2.0f * mRandom.nextFloat() * mRandom.nextFloat();
                if (mRandom.nextFloat() < 0.2f) {
                    w *= 1.9f;
                }
                if (trunk) {
                    w *= 2.1f;
                }
                s.wid[j] = w;
            }

            // 横向步长不等距：有的段一下跨很远、有的段几乎原地，拐点才会显得尖锐
            float acc = 0f;
            s.dx[0] = 0f;
            for (int j = 1; j <= steps; j++) {
                acc += trunk
                        ? (0.45f + 1.45f * mRandom.nextFloat())
                        : (0.25f + 1.75f * mRandom.nextFloat() * mRandom.nextFloat());
                s.dx[j] = acc;
            }
            for (int j = 0; j <= steps; j++) {
                s.dx[j] /= acc;
            }

            // 分叉：一条短枝，自带折角且几乎只往横向走
            if (mRandom.nextFloat() < 0.9f) {
                s.forkAt = 0.25f + 0.5f * mRandom.nextFloat();
                s.forkLen = (8f + 22f * mRandom.nextFloat()) * (0.5f + 0.5f * ds);
                float up = mRandom.nextBoolean() ? -1f : 1f;
                float fy2 = 0f, fdir = up * (0.8f + 1.6f * mRandom.nextFloat()) * vs;
                for (int j = 0; j < 6; j++) {
                    fy2 += fdir;
                    if (mRandom.nextFloat() < 0.4f) {
                        fdir = up * (0.6f + 2.2f * mRandom.nextFloat())
                                * (mRandom.nextFloat() < 0.3f ? -1f : 1f) * vs;
                    }
                    s.forkDy[j] = fy2;
                }
            } else {
                s.forkAt = -1f;
            }
            mStrands.add(s);
        }
    }

    /** 距离系数：3 个字符起 0.15，11 个字符满强度 */
    private static float distanceScale(float distPx, float charW) {
        float chars = distPx / Math.max(8f, charW);
        float v = (chars - 2f) / 9f;
        return Math.max(0.15f, Math.min(1f, v));
    }

    /**
     * 画拖尾光点：头沿着 from→to 缓出滑动，尾巴是头后面一串逐渐变小变淡的点。
     * 到达终点后转成一次小喷发，视觉上「落点有火花」。
     */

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
     * 光标化雷的三段时间线：消散 → 空拍 → 倒放重现。
     */
    private void drawGlide(Canvas canvas, long now) {
        if (mGlideStartMs == 0L) {
            mGlideStartMs = now;
        }
        float t = (now - mGlideStartMs) / (float) mGlideDurMs;
        if (t < 0f) {
            t = 0f;
        }
        if (t > 1f) {
            t = 1f;
        }

        mPaint.setXfermode(mAddMode);
        mPaint.setStrokeCap(Paint.Cap.BUTT);
        if (t < G_DRAIN) {
            // ① 化成雷：从旧位置抽走，往移动方向流散
            drawMorphPhase(canvas, mGlideFromX, mGlideFromY, t / G_DRAIN, false);
        } else if (t >= G_GAP) {
            // ③ 倒放：在新位置从远端往回收，重新聚成竖条
            float p = 1f - (t - G_GAP) / (1f - G_GAP);
            drawMorphPhase(canvas, mGlideToX, mGlideToY, p, true);
        }
        // ② 中间空拍：什么都不画，光标是「消失」的状态
        mPaint.setXfermode(null);

        if (t >= 1f) {
            mGlideActive = false;
        }
    }

    /**
     * 画某一帧。p=1 表示已经完全散掉，p=0 表示还是完整的光标竖条。
     *
     * @param x0      竖条所在的横坐标
     * @param yBottom 竖条底部（光标基线）
     * @param reverse true = 倒放，电丝往回收（-x 方向），越靠外侧越亮
     */
    private void drawMorphPhase(Canvas canvas, float x0, float yBottom, float p, boolean reverse) {
        float amp = mGlideAmp;
        float barH = Math.max(dp(14f), mGlideCharW);
        float ease = p * p * (3f - 2f * p);
        // 正向从旧位置朝新位置流散；倒放在新位置朝旧位置那侧收回，两段都落在 A→B 之间
        float sign = reverse ? -mGlideDir : mGlideDir;
        float ds = distanceScale(mGlideDist, mGlideCharW);
        // 纵向抖动：幅度随消散程度略增，但整体受纵向系数与距离系数约束
        float wob = (0.55f + 1.15f * p) * (0.55f + 0.45f * ds);

        // 1) 光标竖条本身：正向被抽走、倒放时长回来
        int barA = (int) (255f * (1f - p) * 0.95f);
        if (barA > 4) {
            float hh = barH * (reverse ? (1f - p * 0.3f) : (1f - p * 0.9f));
            mPaint.setColor(0xFFFFFFFF);
            mPaint.setAlpha(barA);
            canvas.drawRect(x0 - dp(1.4f), yBottom - hh, x0 + dp(1.4f), yBottom, mPaint);
        }

        // 2) 电丝：破折线 + 随机断缝，头部推进 / 倒放时往回收
        for (int si = 0; si < mStrands.size(); si++) {
            Strand s = mStrands.get(si);
            float lp = (p - s.delay) / (1f - s.delay + 1e-6f);
            if (lp <= 0.001f) {
                continue;
            }
            if (lp > 1f) {
                lp = 1f;
            }
            float reach = s.span * ease;
            if (reach < 1f) {
                continue;
            }
            for (int j = 1; j <= G_STEPS; j++) {
                if (s.gap[j]) {
                    continue;
                }
                float jf0 = s.dx[j - 1];
                float jf1 = s.dx[j];
                float prog = j / (float) G_STEPS;   // 亮度衰减按段数走，不跟横向间距走
                float a = reverse
                        ? s.bright * amp * 1.6f * (1f - lp * 0.75f) * (0.3f + 0.7f * prog)
                        : s.bright * amp * 1.6f * (1f - lp * 0.7f) * (1f - prog * 0.8f);
                if (s.trunk) {
                    // 主通道从头亮到尾，只随进度整体退去
                    a = reverse
                            ? (1f - lp * 0.6f) * (0.55f + 0.45f * prog)
                            : (1f - lp * 0.55f) * (1f - prog * 0.25f);
                }
                // 根部（贴近光标那头）更亮更粗，像从光标里抽出去的
                if (j <= 3) {
                    a *= 1.45f;
                }
                if (a <= 0.012f) {
                    continue;
                }
                mPaint.setColor(0xFFFFFFFF);
                mPaint.setAlpha((int) (Math.min(1f, a) * 255f));
                float lw = s.wid[j] * 1.1f * (1f - prog * (s.trunk ? 0.65f : 0.3f));
                if (j <= 3) {
                    lw *= 1.3f;
                }
                mPaint.setStrokeWidth(Math.max(dp(0.45f), dp(lw)));
                canvas.drawLine(
                        x0 + sign * reach * jf0, yBottom + s.y0 + s.dy[j - 1] * wob,
                        x0 + sign * reach * jf1, yBottom + s.y0 + s.dy[j] * wob,
                        mPaint);
            }

            // 3) 分叉小枝
            if (s.forkAt >= 0f && s.forkAt <= ease) {
                int jj = Math.max(0, Math.min(G_STEPS, Math.round(s.forkAt * G_STEPS)));
                float fxp = x0 + sign * reach * s.dx[jj];
                float fyp = yBottom + s.y0 + s.dy[jj] * wob;
                for (int j = 1; j < 6; j++) {
                    float jf = j / 5f;
                    float a = s.bright * amp * 0.55f * (1f - jf * 0.7f) * (1f - lp * 0.7f);
                    if (a <= 0.012f) {
                        continue;
                    }
                    mPaint.setColor(0xFFFFFFFF);
                    mPaint.setAlpha((int) (Math.min(1f, a) * 255f));
                    mPaint.setStrokeWidth(Math.max(dp(0.28f), dp(0.8f * (1f - jf * 0.5f))));
                    canvas.drawLine(
                            fxp + sign * s.forkLen * (j - 1) / 5f, fyp + s.forkDy[j - 1] * wob,
                            fxp + sign * s.forkLen * j / 5f, fyp + s.forkDy[j] * wob,
                            mPaint);
                }
            }
        }
    }
}