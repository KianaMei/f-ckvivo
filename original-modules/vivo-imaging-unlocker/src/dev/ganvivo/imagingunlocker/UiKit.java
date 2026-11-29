package dev.ganvivo.imagingunlocker;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

/**
 * OriginOS 7 浅色瓷白视觉组件库（零第三方依赖，纯原生绘制）。
 */
final class UiKit {

    // 基础浅色瓷白画布与卡片体系
    static final int BG_CANVAS = 0xFFF4F6FA;
    static final int BG_SURFACE = 0xFFFFFFFF;
    static final int BG_SURFACE_SOFT = 0xFFF6F8FC;
    static final int BG_SEGMENT_TRACK = 0xFFE9EEF6;
    static final int BG_HERO_START = 0xFFFFFFFF;
    static final int BG_HERO_END = 0xFFEEF4FF;

    static final int STROKE_CARD = 0xFFE8EDF5;
    static final int STROKE_SUBTLE = 0xFFE2E8F2;
    static final int DIVIDER = 0xFFEDF1F7;

    static final int TEXT_PRIMARY = 0xFF111827;
    static final int TEXT_SECONDARY = 0xFF566073;
    static final int TEXT_TERTIARY = 0xFF8B95A8;

    // 品牌与功能语义色（高辨识低饱和浅底）
    static final int ACCENT_BLUE = 0xFF2F5BFF;
    static final int ACCENT_BLUE_BG = 0xFFEDF1FF;

    static final int ACCENT_EMERALD = 0xFF0E9F6E;
    static final int ACCENT_EMERALD_BG = 0xFFECFDF5;

    static final int ACCENT_AMBER = 0xFFB8620A;
    static final int ACCENT_AMBER_BG = 0xFFFFF6EA;

    static final int ACCENT_CORAL = 0xFFD95626;
    static final int ACCENT_CORAL_BG = 0xFFFFF1EB;

    static final int ACCENT_INDIGO = 0xFF4F46E5;
    static final int ACCENT_INDIGO_BG = 0xFFEEF0FF;

    static final int ACCENT_TEAL = 0xFF0B7E96;
    static final int ACCENT_TEAL_BG = 0xFFEBF9FC;

    static final int ACCENT_VIOLET = 0xFF6D3FD1;
    static final int ACCENT_VIOLET_BG = 0xFFF3EEFF;

    static final int ACCENT_ROSE = 0xFFC73866;
    static final int ACCENT_ROSE_BG = 0xFFFFEEF4;

    static final int RIPPLE_LIGHT = 0x160F172A;
    static final int RIPPLE_BLUE = 0x222F5BFF;

    // 矢量图标常量
    static final int ICON_APERTURE = 1;
    static final int ICON_WATERMARK = 2;
    static final int ICON_STREET = 3;
    static final int ICON_CINEMA = 4;
    static final int ICON_MOUNTAIN = 5;
    static final int ICON_SPATIAL = 6;
    static final int ICON_SPARKLES = 7;
    static final int ICON_STAMP = 8;
    static final int ICON_CAMERA_MINI = 9;
    static final int ICON_GALLERY_MINI = 10;
    static final int ICON_INFO = 11;
    static final int ICON_SHIELD = 12;

    static final Typeface FONT_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface FONT_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private UiKit() {
    }

    static int dp(Context ctx, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    static float dpf(Context ctx, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }

    static GradientDrawable roundedRect(Context ctx, int fillColor, float radiusDp,
            float strokeDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(dpf(ctx, radiusDp));
        if (strokeDp > 0f) {
            gd.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return gd;
    }

    static GradientDrawable gradientRoundedRect(Context ctx, int startColor, int endColor,
            float radiusDp, float strokeDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[] { startColor, endColor });
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dpf(ctx, radiusDp));
        if (strokeDp > 0f) {
            gd.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return gd;
    }

    static Drawable rippleRounded(Context ctx, int fillColor, int rippleColor,
            float radiusDp, float strokeDp, int strokeColor) {
        GradientDrawable content = roundedRect(ctx, fillColor, radiusDp, strokeDp, strokeColor);
        GradientDrawable mask = roundedRect(ctx, Color.WHITE, radiusDp, 0f, 0);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static TextView createBadge(Context ctx, String text, int textColor, int bgColor,
            float textSp, float hPadDp, float vPadDp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(FONT_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, hPadDp), dp(ctx, vPadDp), dp(ctx, hPadDp), dp(ctx, vPadDp));
        tv.setBackground(roundedRect(ctx, bgColor, 999f, 0f, 0));
        return tv;
    }

    static TextView createChip(Context ctx, String text, int textColor, int bgColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(FONT_REGULAR);
        tv.setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4));
        tv.setBackground(roundedRect(ctx, bgColor, 8f, 0f, 0));
        return tv;
    }

    static View createDivider(Context ctx, int marginStartDp) {
        View v = new View(ctx);
        v.setBackgroundColor(DIVIDER);
        ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 0.7f)));
        lp.leftMargin = dp(ctx, marginStartDp);
        v.setLayoutParams(lp);
        return v;
    }

    /**
     * OriginOS 风格胶囊滑动开关（平滑插值 + 轻震动反馈）。
     */
    static final class OriginSwitchView extends View {

        interface OnToggleListener {
            boolean onToggle(OriginSwitchView view, boolean targetChecked);
        }

        private static final int TRACK_OFF = 0xFFD9E0EC;
        private static final int TRACK_ON = ACCENT_BLUE;

        private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mTrackRect = new RectF();
        private final ArgbEvaluator mColorEval = new ArgbEvaluator();

        private boolean mChecked;
        private float mProgress;
        private ValueAnimator mAnim;
        private OnToggleListener mListener;

        OriginSwitchView(Context ctx) {
            super(ctx);
            mTrackPaint.setStyle(Paint.Style.FILL);
            mThumbPaint.setStyle(Paint.Style.FILL);
            mThumbPaint.setColor(Color.WHITE);
            mShadowPaint.setStyle(Paint.Style.FILL);
            mShadowPaint.setColor(0x1E0F172A);
            setClickable(true);
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean next = !mChecked;
                    if (mListener != null) {
                        boolean accepted = mListener.onToggle(OriginSwitchView.this, next);
                        if (!accepted) {
                            return;
                        }
                    }
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    setChecked(next, true);
                }
            });
        }

        void setOnToggleListener(OnToggleListener listener) {
            mListener = listener;
        }

        boolean isChecked() {
            return mChecked;
        }

        void setChecked(boolean checked, boolean animate) {
            mChecked = checked;
            float target = checked ? 1f : 0f;
            if (mAnim != null) {
                mAnim.cancel();
            }
            if (!animate) {
                mProgress = target;
                invalidate();
                return;
            }
            mAnim = ValueAnimator.ofFloat(mProgress, target);
            mAnim.setDuration(190L);
            mAnim.setInterpolator(new DecelerateInterpolator(1.6f));
            mAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    mProgress = ((Float) animation.getAnimatedValue()).floatValue();
                    invalidate();
                }
            });
            mAnim.start();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(getContext(), 48), dp(getContext(), 28));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float radius = h / 2f;

            int trackColor = ((Integer) mColorEval.evaluate(mProgress, TRACK_OFF, TRACK_ON)).intValue();
            mTrackPaint.setColor(trackColor);
            mTrackRect.set(0f, 0f, w, h);
            canvas.drawRoundRect(mTrackRect, radius, radius, mTrackPaint);

            float inset = dpf(getContext(), 3f);
            float thumbR = (h - inset * 2f) / 2f;
            float cx = inset + thumbR + mProgress * (w - (inset + thumbR) * 2f);
            float cy = h / 2f;

            canvas.drawCircle(cx, cy + dpf(getContext(), 1f), thumbR, mShadowPaint);
            canvas.drawCircle(cx, cy, thumbR, mThumbPaint);
        }
    }

    /**
     * 轻量自动换行流式布局（兼容折叠屏内外屏任意宽度）。
     */
    static final class FlowLayout extends ViewGroup {

        private final int mHSpace;
        private final int mVSpace;

        FlowLayout(Context ctx, int hSpaceDp, int vSpaceDp) {
            super(ctx);
            mHSpace = dp(ctx, hSpaceDp);
            mVSpace = dp(ctx, vSpaceDp);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int padH = getPaddingLeft() + getPaddingRight();
            int availW = (widthMode == MeasureSpec.UNSPECIFIED) ? Integer.MAX_VALUE : Math.max(0, maxWidth - padH);

            int x = 0;
            int y = 0;
            int rowH = 0;
            int maxRowW = 0;

            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) {
                    continue;
                }
                measureChild(child,
                        MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > availW) {
                    y += rowH + mVSpace;
                    x = 0;
                    rowH = 0;
                }
                x += cw;
                if (x > maxRowW) {
                    maxRowW = x;
                }
                x += mHSpace;
                if (ch > rowH) {
                    rowH = ch;
                }
            }
            int totalH = y + rowH + getPaddingTop() + getPaddingBottom();
            int resolvedW = (widthMode == MeasureSpec.EXACTLY) ? maxWidth : (maxRowW + padH);
            setMeasuredDimension(resolvedW, totalH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int availW = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int leftStart = getPaddingLeft();
            int rightLimit = leftStart + availW;
            int y = getPaddingTop();
            int count = getChildCount();
            int i = 0;

            while (i < count) {
                int rowStart = i;
                int x = leftStart;
                int rowH = 0;
                while (i < count) {
                    View child = getChildAt(i);
                    if (child.getVisibility() == GONE) {
                        i++;
                        continue;
                    }
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    if (x > leftStart && x + cw > rightLimit) {
                        break;
                    }
                    x += cw + mHSpace;
                    if (ch > rowH) {
                        rowH = ch;
                    }
                    i++;
                }
                int lx = leftStart;
                for (int j = rowStart; j < i; j++) {
                    View child = getChildAt(j);
                    if (child.getVisibility() == GONE) {
                        continue;
                    }
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int dy = (rowH - ch) / 2;
                    child.layout(lx, y + dy, lx + cw, y + dy + ch);
                    lx += cw + mHSpace;
                }
                y += rowH + mVSpace;
            }
        }
    }

    /**
     * 纯矢量线性图标控件（24×24 标准网格按 DPI 清晰缩放）。
     */
    static final class VectorIconView extends View {

        private final int mType;
        private final int mColor;
        private final Paint mStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private final RectF mRect = new RectF();

        VectorIconView(Context ctx, int type, int color) {
            super(ctx);
            mType = type;
            mColor = color;
            mStroke.setStyle(Paint.Style.STROKE);
            mStroke.setColor(color);
            mStroke.setStrokeCap(Paint.Cap.ROUND);
            mStroke.setStrokeJoin(Paint.Join.ROUND);
            mFill.setStyle(Paint.Style.FILL);
            mFill.setColor(color);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h) / 24f;
            float dx = (w - 24f * s) / 2f;
            float dy = (h - 24f * s) / 2f;
            c.save();
            c.translate(dx, dy);
            mStroke.setStrokeWidth(1.85f * s);
            mStroke.setColor(mColor);
            mFill.setColor(mColor);

            switch (mType) {
                case ICON_APERTURE:
                    drawAperture(c, s);
                    break;
                case ICON_WATERMARK:
                    drawWatermark(c, s);
                    break;
                case ICON_STREET:
                    drawCamera(c, s, true);
                    break;
                case ICON_CINEMA:
                    drawCinema(c, s);
                    break;
                case ICON_MOUNTAIN:
                    drawMountain(c, s);
                    break;
                case ICON_SPATIAL:
                    drawSpatial(c, s);
                    break;
                case ICON_SPARKLES:
                    drawSparkles(c, s);
                    break;
                case ICON_STAMP:
                    drawStamp(c, s);
                    break;
                case ICON_CAMERA_MINI:
                    drawCamera(c, s, false);
                    break;
                case ICON_GALLERY_MINI:
                    drawGalleryMini(c, s);
                    break;
                case ICON_INFO:
                    drawInfo(c, s);
                    break;
                case ICON_SHIELD:
                    drawShield(c, s);
                    break;
                default:
                    break;
            }
            c.restore();
        }

        private void drawAperture(Canvas c, float s) {
            mFill.setColor(0xFF1E40AF);
            c.drawCircle(12f * s, 12f * s, 10.5f * s, mFill);
            mFill.setColor(0xFF2F5BFF);
            c.drawCircle(12f * s, 12f * s, 7.6f * s, mFill);
            mFill.setColor(0xFF0F1E4A);
            c.drawCircle(12f * s, 12f * s, 4.9f * s, mFill);
            mFill.setColor(Color.WHITE);
            c.drawCircle(14.1f * s, 9.9f * s, 1.45f * s, mFill);
            mFill.setColor(0xFFF05252);
            c.drawCircle(19.3f * s, 4.7f * s, 1.85f * s, mFill);
        }

        private void drawWatermark(Canvas c, float s) {
            mRect.set(3.5f * s, 4.5f * s, 20.5f * s, 19.5f * s);
            c.drawRoundRect(mRect, 3.2f * s, 3.2f * s, mStroke);
            c.drawLine(3.5f * s, 15.2f * s, 20.5f * s, 15.2f * s, mStroke);
            c.drawCircle(8.5f * s, 9.6f * s, 1.5f * s, mFill);
            mPath.reset();
            mPath.moveTo(10.5f * s, 15.2f * s);
            mPath.lineTo(14.4f * s, 10.2f * s);
            mPath.lineTo(18.5f * s, 15.2f * s);
            c.drawPath(mPath, mStroke);
            c.drawLine(7.5f * s, 17.4f * s, 13.5f * s, 17.4f * s, mStroke);
        }

        private void drawCamera(Canvas c, float s, boolean showDot) {
            mPath.reset();
            mPath.moveTo(7.5f * s, 7f * s);
            mPath.lineTo(9.1f * s, 4.8f * s);
            mPath.lineTo(14.9f * s, 4.8f * s);
            mPath.lineTo(16.5f * s, 7f * s);
            c.drawPath(mPath, mStroke);
            mRect.set(3.2f * s, 7f * s, 20.8f * s, 19.2f * s);
            c.drawRoundRect(mRect, 3.2f * s, 3.2f * s, mStroke);
            c.drawCircle(12f * s, 13.1f * s, 3.3f * s, mStroke);
            if (showDot) {
                c.drawCircle(17.5f * s, 10f * s, 1.0f * s, mFill);
            }
        }

        private void drawCinema(Canvas c, float s) {
            mRect.set(3.2f * s, 5.2f * s, 20.8f * s, 18.8f * s);
            c.drawRoundRect(mRect, 3.0f * s, 3.0f * s, mStroke);
            c.drawLine(7.2f * s, 5.2f * s, 7.2f * s, 18.8f * s, mStroke);
            c.drawLine(16.8f * s, 5.2f * s, 16.8f * s, 18.8f * s, mStroke);
            c.drawLine(3.2f * s, 9.7f * s, 7.2f * s, 9.7f * s, mStroke);
            c.drawLine(3.2f * s, 14.3f * s, 7.2f * s, 14.3f * s, mStroke);
            c.drawLine(16.8f * s, 9.7f * s, 20.8f * s, 9.7f * s, mStroke);
            c.drawLine(16.8f * s, 14.3f * s, 20.8f * s, 14.3f * s, mStroke);
            mPath.reset();
            mPath.moveTo(10.6f * s, 9.5f * s);
            mPath.lineTo(14.5f * s, 12f * s);
            mPath.lineTo(10.6f * s, 14.5f * s);
            mPath.close();
            c.drawPath(mPath, mFill);
        }

        private void drawMountain(Canvas c, float s) {
            mPath.reset();
            mPath.moveTo(3f * s, 18.5f * s);
            mPath.lineTo(9.2f * s, 9.2f * s);
            mPath.lineTo(13.6f * s, 15.2f * s);
            mPath.lineTo(16.5f * s, 11.4f * s);
            mPath.lineTo(21f * s, 18.5f * s);
            mPath.close();
            c.drawPath(mPath, mStroke);
            // 星空微星
            c.drawLine(17.5f * s, 4.5f * s, 17.5f * s, 8.1f * s, mStroke);
            c.drawLine(15.7f * s, 6.3f * s, 19.3f * s, 6.3f * s, mStroke);
        }

        private void drawSpatial(Canvas c, float s) {
            mPath.reset();
            mPath.moveTo(12f * s, 3.2f * s);
            mPath.lineTo(19.8f * s, 7.6f * s);
            mPath.lineTo(19.8f * s, 16.4f * s);
            mPath.lineTo(12f * s, 20.8f * s);
            mPath.lineTo(4.2f * s, 16.4f * s);
            mPath.lineTo(4.2f * s, 7.6f * s);
            mPath.close();
            c.drawPath(mPath, mStroke);
            c.drawLine(12f * s, 12f * s, 19.8f * s, 7.6f * s, mStroke);
            c.drawLine(12f * s, 12f * s, 4.2f * s, 7.6f * s, mStroke);
            c.drawLine(12f * s, 12f * s, 12f * s, 20.8f * s, mStroke);
        }

        private void drawSparkles(Canvas c, float s) {
            mPath.reset();
            mPath.moveTo(10.5f * s, 3.8f * s);
            mPath.quadTo(10.5f * s, 10.5f * s, 17.2f * s, 10.5f * s);
            mPath.quadTo(10.5f * s, 10.5f * s, 10.5f * s, 17.2f * s);
            mPath.quadTo(10.5f * s, 10.5f * s, 3.8f * s, 10.5f * s);
            mPath.quadTo(10.5f * s, 10.5f * s, 10.5f * s, 3.8f * s);
            mPath.close();
            c.drawPath(mPath, mStroke);
            mPath.reset();
            mPath.moveTo(18f * s, 14.5f * s);
            mPath.quadTo(18f * s, 17.6f * s, 21.1f * s, 17.6f * s);
            mPath.quadTo(18f * s, 17.6f * s, 18f * s, 20.7f * s);
            mPath.quadTo(18f * s, 17.6f * s, 14.9f * s, 17.6f * s);
            mPath.quadTo(18f * s, 17.6f * s, 18f * s, 14.5f * s);
            mPath.close();
            c.drawPath(mPath, mFill);
        }

        private void drawStamp(Canvas c, float s) {
            mRect.set(4f * s, 3.8f * s, 20f * s, 20.2f * s);
            c.drawRoundRect(mRect, 3.2f * s, 3.2f * s, mStroke);
            mRect.set(6.8f * s, 6.5f * s, 17.2f * s, 14.2f * s);
            c.drawRoundRect(mRect, 1.5f * s, 1.5f * s, mStroke);
            c.drawLine(7.5f * s, 17.2f * s, 13.2f * s, 17.2f * s, mStroke);
            c.drawCircle(16.4f * s, 17.2f * s, 1.25f * s, mFill);
        }

        private void drawGalleryMini(Canvas c, float s) {
            mRect.set(3.5f * s, 4.5f * s, 20.5f * s, 19.5f * s);
            c.drawRoundRect(mRect, 3.2f * s, 3.2f * s, mStroke);
            c.drawCircle(8.6f * s, 9.4f * s, 1.5f * s, mFill);
            mPath.reset();
            mPath.moveTo(4.6f * s, 18.2f * s);
            mPath.lineTo(10.5f * s, 12.6f * s);
            mPath.lineTo(13.8f * s, 15.6f * s);
            mPath.lineTo(16.4f * s, 12.8f * s);
            mPath.lineTo(19.6f * s, 16.8f * s);
            c.drawPath(mPath, mStroke);
        }

        private void drawInfo(Canvas c, float s) {
            c.drawCircle(12f * s, 12f * s, 8.8f * s, mStroke);
            c.drawCircle(12f * s, 8.3f * s, 1.15f * s, mFill);
            c.drawLine(12f * s, 11.4f * s, 12f * s, 16.2f * s, mStroke);
        }

        private void drawShield(Canvas c, float s) {
            mPath.reset();
            mPath.moveTo(12f * s, 3.2f * s);
            mPath.lineTo(19.2f * s, 6.2f * s);
            mPath.lineTo(19.2f * s, 11.8f * s);
            mPath.quadTo(19.2f * s, 17.4f * s, 12f * s, 20.8f * s);
            mPath.quadTo(4.8f * s, 17.4f * s, 4.8f * s, 11.8f * s);
            mPath.lineTo(4.8f * s, 6.2f * s);
            mPath.close();
            c.drawPath(mPath, mStroke);
            mPath.reset();
            mPath.moveTo(8.8f * s, 12.1f * s);
            mPath.lineTo(11.1f * s, 14.4f * s);
            mPath.lineTo(15.6f * s, 9.6f * s);
            c.drawPath(mPath, mStroke);
        }
    }
}
