package com.yungbae.coversplit;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

import java.util.ArrayList;
import java.util.List;

/**
 * Liquid 60fps macOS Dock Magnification / Genie-Wave Continuous Alphabet Slider (Pure White Text Only).
 *
 * Physics & Design:
 *  - Pure #FFFFFF text ONLY — zero boxes, pills, borders, or visual clutter.
 *  - Wide organic Gaussian wave cascading across 5–6 neighbors with real macOS Dock axial
 *    neighbor spreading (magnified letters gently push neighbors apart so they never collide)
 *    and deep perpendicular genie arc bowing cleanly away from your fingertip.
 *  - Continuous scrubbing reports both active letter AND exact sub-letter fraction [0..1]
 *    for silky 60fps continuous list/grid scrolling without destructive re-filtering.
 *  - Supports all 4 sides & orientations: Right, Left, Top, Bottom.
 */
final class CoverDockIndexBar extends View {

    interface OnDockScrubListener {
        /**
         * @param letter Active letter (0 = top '•' / All)
         * @param index Exact item index in the bar
         * @param exactPos Continuous floating index [0 .. count-1] for fluid continuous scrolling
         * @param isUserScrubbing true while finger is dragging/touching
         */
        void onDockScrub(char letter, int index, float exactPos, boolean isUserScrubbing);
    }

    private final float mDensity;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Character> mLetters = new ArrayList<>();
    private final List<String> mLabels = new ArrayList<>();

    private int mSide = CoverAppFolderStore.DOCK_RIGHT;
    private float mBaseTextPx;
    private float mMaxScale = 2.10f;
    private char mSelectedLetter = 0; // 0 = Top ('•')
    private OnDockScrubListener mListener;

    // Continuous fluid spring physics (hand-strength velocity reactive!)
    private boolean mTouching = false;
    private float mTargetPos = -1f;     // Raw finger position along bar axis
    private float mSmoothPos = -1f;     // Underdamped spring-tracked finger position
    private float mPosVelocity = 0f;    // Spring velocity along axis (hand strength!)
    private float mWaveEnergy = 0f;     // 0..1.35 dynamic liquid envelope (boosted by hand speed)
    private float mEnergyVel = 0f;      // Underdamped spring velocity for bouncy release
    private float mHandStrength = 0f;   // 0..1 smoothed scrub speed boost
    private float mLastRawCoord = -1f;
    private long mLastTouchMs = 0L;
    private int mLastHapticIdx = -1;
    private boolean mVsyncRunning = false;
    private long mLastFrameNs = 0L;

    private float[] mItemScales = new float[0];
    private float[] mItemAlphas = new float[0];
    private float[] mItemWaves = new float[0];
    private float[] mItemSpread = new float[0]; // Axial push away from hovered letter (macOS Dock spread!)

    private final Choreographer.FrameCallback mFrameCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!mVsyncRunning) return;
            float dt = (mLastFrameNs > 0L)
                    ? Math.min(0.04f, Math.max(0.004f, (frameTimeNanos - mLastFrameNs) / 1_000_000_000f))
                    : 0.0167f;
            mLastFrameNs = frameTimeNanos;

            // Underdamped spring for finger position (lively hand-strength elasticity!)
            if (mTargetPos >= 0f && (mTouching || mWaveEnergy > 0.01f)) {
                if (mSmoothPos < 0f) {
                    mSmoothPos = mTargetPos;
                    mPosVelocity = 0f;
                } else {
                    float stiffness = mTouching ? 360f : 220f;
                    float damping = mTouching ? 26f : 18f;
                    float acc = (mTargetPos - mSmoothPos) * stiffness - mPosVelocity * damping;
                    mPosVelocity += acc * dt;
                    mSmoothPos += mPosVelocity * dt;
                }
            }

            // Decay hand-strength scrub boost smoothly
            mHandStrength *= (float) Math.exp((mTouching ? -6f : -10f) * dt);

            // Underdamped harmonic spring for wave envelope (bouncy elastic rebound on release!)
            float targetEnergy = mTouching ? (1.0f + mHandStrength * 0.28f) : 0f;
            float eStiff = mTouching ? 290f : 200f;
            float eDamp = mTouching ? 20f : 15f;
            float eAcc = (targetEnergy - mWaveEnergy) * eStiff - mEnergyVel * eDamp;
            mEnergyVel += eAcc * dt;
            mWaveEnergy += mEnergyVel * dt;
            if (mWaveEnergy < -0.10f) mWaveEnergy = -0.10f;

            float itemK = 1f - (float) Math.exp((mTouching ? -30f : -16f) * dt);

            int n = mLetters.size();
            ensureArrays(n);
            boolean stillMoving = Math.abs(targetEnergy - mWaveEnergy) > 0.004f
                    || Math.abs(mEnergyVel) > 0.02f
                    || Math.abs(mPosVelocity) > 0.8f;

            float span = isVertical() ? getHeight() : getWidth();
            float padStart = dp(10);
            float padEnd = dp(10);
            float usable = Math.max(1f, span - padStart - padEnd);
            float step = (n > 0) ? (usable / n) : usable;

            // Wide lush Gaussian radius covering ~5-6 letters for authentic macOS Dock wave
            float sigma = Math.max(step * 2.85f, dp(48));
            float twoSigmaSq = 2f * sigma * sigma;
            float maxAxialPush = Math.min(dp(10f), step * 0.65f) * ((mMaxScale - 1f) / 1.1f);

            for (int i = 0; i < n; i++) {
                float center = padStart + step * (i + 0.5f);
                float g = 0f;
                float spread = 0f;

                if (Math.abs(mWaveEnergy) > 0.002f && mSmoothPos >= 0f) {
                    float dist = center - mSmoothPos;
                    float expVal = (float) Math.exp(-(dist * dist) / twoSigmaSq);
                    g = expVal * Math.max(0f, mWaveEnergy);
                    // Derivative of Gaussian pushes neighbors smoothly outward away from focal letter!
                    float normDist = dist / sigma;
                    spread = normDist * expVal * mWaveEnergy * maxAxialPush * 1.65f;
                }

                boolean isSel = (mLetters.get(i).charValue() == mSelectedLetter);
                float restScale = isSel ? 1.24f : 1.0f;
                float restAlpha = isSel ? 0.96f : 0.40f;

                float targetScale = Math.max(restScale, 1.0f + (mMaxScale - 1.0f) * g);
                float targetAlpha = Math.max(restAlpha, 0.40f + 0.60f * g);

                mItemScales[i] += (targetScale - mItemScales[i]) * itemK;
                mItemAlphas[i] += (targetAlpha - mItemAlphas[i]) * itemK;
                mItemWaves[i] += (g - mItemWaves[i]) * itemK;
                mItemSpread[i] += (spread - mItemSpread[i]) * itemK;

                if (Math.abs(targetScale - mItemScales[i]) > 0.003f
                        || Math.abs(targetAlpha - mItemAlphas[i]) > 0.004f
                        || Math.abs(g - mItemWaves[i]) > 0.003f
                        || Math.abs(spread - mItemSpread[i]) > 0.08f) {
                    stillMoving = true;
                }
            }

            invalidate();
            if (stillMoving || mTouching) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                mVsyncRunning = false;
                mLastFrameNs = 0L;
                if (!mTouching) {
                    mWaveEnergy = 0f;
                    mEnergyVel = 0f;
                    mSmoothPos = -1f;
                    mPosVelocity = 0f;
                }
            }
        }
    };

    CoverDockIndexBar(Context context, float density) {
        super(context);
        mDensity = density;
        mBaseTextPx = sp(11f);

        mPaint.setColor(Color.WHITE);
        mPaint.setTextAlign(Paint.Align.CENTER);
        try {
            mPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, 600, false));
        } catch (Throwable ignored) {
            mPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }
        setClickable(true);
    }

    void setOnDockScrubListener(OnDockScrubListener l) {
        mListener = l;
    }

    void configure(int side, int sizeSp, int scalePct) {
        mSide = side;
        mBaseTextPx = sp(Math.max(8, Math.min(16, sizeSp)));
        mMaxScale = Math.max(1.30f, Math.min(2.85f, scalePct / 100f));
        requestLayout();
        kickVsync();
    }

    void setLetters(List<Character> letters, char selectedLetter) {
        mLetters.clear();
        mLabels.clear();
        mLetters.add(Character.valueOf((char) 0));
        mLabels.add("\u2022");
        if (letters != null) {
            for (Character c : letters) {
                if (c != null) {
                    mLetters.add(c);
                    mLabels.add(String.valueOf(c));
                }
            }
        }
        mSelectedLetter = selectedLetter;
        ensureArrays(mLetters.size());
        kickVsync();
    }

    void setSelectedLetterSilently(char letter) {
        if (!mTouching && mSelectedLetter != letter) {
            mSelectedLetter = letter;
            kickVsync();
        }
    }

    boolean isVertical() {
        return mSide == CoverAppFolderStore.DOCK_RIGHT || mSide == CoverAppFolderStore.DOCK_LEFT;
    }

    private void ensureArrays(int n) {
        if (mItemScales.length != n) {
            mItemScales = new float[n];
            mItemAlphas = new float[n];
            mItemWaves = new float[n];
            mItemSpread = new float[n];
            for (int i = 0; i < n; i++) {
                boolean isSel = (i < mLetters.size() && mLetters.get(i).charValue() == mSelectedLetter);
                mItemScales[i] = isSel ? 1.24f : 1.0f;
                mItemAlphas[i] = isSel ? 0.96f : 0.40f;
                mItemWaves[i] = 0f;
                mItemSpread[i] = 0f;
            }
        }
    }

    private void kickVsync() {
        if (!mVsyncRunning) {
            mVsyncRunning = true;
            mLastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(mFrameCb);
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mVsyncRunning = false;
        try {
            Choreographer.getInstance().removeFrameCallback(mFrameCb);
        } catch (Throwable ignored) {
        }
    }

    private boolean isInActiveTouchStrip(MotionEvent ev) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return false;
        float x = ev.getX();
        float y = ev.getY();
        if (mSide == CoverAppFolderStore.DOCK_RIGHT) {
            return x >= w - dp(24);
        } else if (mSide == CoverAppFolderStore.DOCK_LEFT) {
            return x <= dp(24);
        } else if (mSide == CoverAppFolderStore.DOCK_TOP) {
            return y <= dp(26);
        } else {
            return y >= h - dp(26);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int n = mLetters.size();
        if (n == 0) return false;

        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // Only grab touches that actually start on the narrow letter strip — let touches in
            // the invisible genie-wave overflow zone pass straight through to the app grid icons!
            if (!isInActiveTouchStrip(ev)) {
                mTouching = false;
                return false;
            }
        } else if (!mTouching) {
            return false;
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            ViewParent p = getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(true);
                p = p.getParent();
            }
            mTouching = true;
            float coord = isVertical() ? ev.getY() : ev.getX();
            float span = isVertical() ? getHeight() : getWidth();
            mTargetPos = Math.max(0f, Math.min(span, coord));
            long nowMs = ev.getEventTime();
            if (action == MotionEvent.ACTION_DOWN) {
                mSmoothPos = mTargetPos;
                mPosVelocity = 0f;
                mEnergyVel = 4.2f; // crisp spring pop-in on finger touch!
                mHandStrength = 0.15f;
                mLastRawCoord = coord;
                mLastTouchMs = nowMs;
            } else {
                long dtMs = Math.max(4L, nowMs - mLastTouchMs);
                float speedPxPerSec = Math.abs(coord - mLastRawCoord) * 1000f / dtMs;
                float normSpeed = Math.min(1f, speedPxPerSec / (1400f * mDensity));
                mHandStrength = mHandStrength * 0.65f + normSpeed * 0.35f;
                mLastRawCoord = coord;
                mLastTouchMs = nowMs;
            }

            float padStart = dp(10);
            float padEnd = dp(10);
            float usable = Math.max(1f, span - padStart - padEnd);
            float fracIdx = ((mTargetPos - padStart) / usable) * n - 0.5f;
            float clampedExact = Math.max(0f, Math.min(n - 1f, fracIdx));
            int idx = Math.max(0, Math.min(n - 1, Math.round(clampedExact)));
            char letter = mLetters.get(idx).charValue();

            if (idx != mLastHapticIdx) {
                mLastHapticIdx = idx;
                mSelectedLetter = letter;
                try {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                } catch (Throwable ignored) {
                }
            }
            if (mListener != null) {
                mListener.onDockScrub(letter, idx, clampedExact, true);
            }
            kickVsync();
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mTouching = false;
            mLastHapticIdx = -1;
            // Hand-strength reactive spring kick on release!
            mEnergyVel = -(2.4f + mHandStrength * 4.2f);
            ViewParent p = getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(false);
                p = p.getParent();
            }
            kickVsync();
            return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int n = mLetters.size();
        if (n == 0) return;
        ensureArrays(n);

        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean vertical = isVertical();
        float span = vertical ? h : w;
        float padStart = dp(10);
        float padEnd = dp(10);
        float usable = Math.max(1f, span - padStart - padEnd);
        float step = usable / n;

        float autoBase = Math.min(mBaseTextPx, Math.max(sp(7.5f), step * (vertical ? 0.80f : 0.64f)));
        float genieScaleFactor = (mMaxScale - 1f) / 1.1f;
        float maxGenieShift = dp(vertical ? 24f : 15f) * genieScaleFactor;

        for (int i = 0; i < n; i++) {
            float sc = mItemScales[i];
            float al = mItemAlphas[i];
            float wv = mItemWaves[i];
            float spOff = mItemSpread[i];

            float textSize = autoBase * sc;
            mPaint.setTextSize(textSize);
            mPaint.setAlpha(Math.max(42, Math.min(255, Math.round(al * 255f))));

            Paint.FontMetrics fm = mPaint.getFontMetrics();
            float baselineOff = -(fm.ascent + fm.descent) * 0.5f;

            float cx;
            float cy;
            if (vertical) {
                cy = padStart + step * (i + 0.5f) + spOff;
                if (mSide == CoverAppFolderStore.DOCK_RIGHT) {
                    cx = w - dp(11) - maxGenieShift * wv;
                } else {
                    cx = dp(11) + maxGenieShift * wv;
                }
            } else {
                cx = padStart + step * (i + 0.5f) + spOff;
                if (mSide == CoverAppFolderStore.DOCK_TOP) {
                    cy = dp(11) + maxGenieShift * wv;
                } else {
                    cy = h - dp(11) - maxGenieShift * wv;
                }
            }

            canvas.drawText(mLabels.get(i), cx, cy + baselineOff, mPaint);
        }
    }

    private float dp(float v) {
        return v * mDensity;
    }

    private float sp(float v) {
        return v * mDensity;
    }
}
