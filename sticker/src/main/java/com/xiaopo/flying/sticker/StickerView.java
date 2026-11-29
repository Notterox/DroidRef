package com.xiaopo.flying.sticker;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.databinding.ObservableArrayList;
import androidx.databinding.ObservableField;

import com.xiaopo.flying.sticker.iconEvents.CropIconEvent;
import com.xiaopo.flying.sticker.iconEvents.RotateIconEvent;
import com.xiaopo.flying.sticker.iconEvents.ZoomIconEvent;

import org.jetbrains.annotations.NotNull;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import timber.log.Timber;

/**
 * Sticker View
 *
 * @author wupanjie
 */
public class StickerView extends FrameLayout {

    private GestureDetector gestureDetector;

    private final boolean showIcons;
    private final boolean showBorder;

    @IntDef(flag = true, value = {FLIP_HORIZONTALLY, FLIP_VERTICALLY})
    @Retention(RetentionPolicy.SOURCE)
    public @interface Flip {
    }

    public static final int FLIP_HORIZONTALLY = 1;
    public static final int FLIP_VERTICALLY = 1 << 1;

    /** New images bigger than this fraction of the view are shrunk on the canvas to fit it. */
    public static final float FIT_TO_VIEW_FRACTION = 0.8f;

    private List<Sticker> stickers = new ArrayList<>();
    private final List<BitmapStickerIcon> icons = new ArrayList<>(4);
    private final List<BitmapStickerIcon> cropIcons = new ArrayList<>(4);
    /** The selection handles this view was built with; binding can replace [icons] but not these. */
    private final List<BitmapStickerIcon> defaultIcons = new ArrayList<>(5);
    private ObservableField<List<BitmapStickerIcon>> activeIcons = new ObservableField<>(new ArrayList<>(4));

    private final Paint borderPaint = new Paint();
    private final Paint iconPaint = new Paint();
    private final Paint auxiliaryLinePaint = new Paint();

    private final RectF stickerRect = new RectF();

    private final Matrix sizeMatrix = new Matrix();

    private final ObservableMatrix canvasMatrix = new ObservableMatrix();

    private final float[] bitmapPoints = new float[8];
    private final float[] bounds = new float[8];

    private Sticker handlingSticker;

    private boolean isLocked;
    private boolean constrained;
    private boolean rotationEnabled;
    private boolean mustLockToPan;

    private boolean isCropActive;

    @ColorInt
    private final int accentColor;

    @ColorInt
    private final int dashColor;

    @StickerViewModel.ActionMode
    private int currentMode;

    // Look of the board and of the selection (see the DroidRef redesign).
    private final float dp;
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cropDimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cropLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cropGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cropBracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] screenPoints = new float[8];
    private final Path scratchPath = new Path();
    private boolean showReadout = true;
    private boolean showHandles = true;
    @Nullable private StickerDecorator decorator;

    /** Lets the app draw extra layers (ink) together with the stickers. */
    public interface StickerDecorator {
        /** Called right after a sticker is drawn, with the canvas untransformed. */
        void afterSticker(@NonNull Canvas canvas, @NonNull Sticker sticker);

        /** Called after all stickers, before the selection is drawn. */
        void afterStickers(@NonNull Canvas canvas);
    }

    private BitmapStickerIcon currentIcon;

    public StickerView(Context context) {
        this(context, null);
    }

    public StickerView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    /** Redraws when a sharper level of an image has been decoded. */
    private final Runnable onLevelLoaded = this::postInvalidateOnAnimation;

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ImageLevels.INSTANCE.addListener(onLevelLoaded);
    }

    @Override
    protected void onDetachedFromWindow() {
        ImageLevels.INSTANCE.removeListener(onLevelLoaded);
        super.onDetachedFromWindow();
    }

    public StickerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        if (!isInEditMode()) ImageLevels.INSTANCE.configure(context);
        TypedArray a = null;
        try {
            a = context.obtainStyledAttributes(attrs, R.styleable.StickerView);
            showIcons = a.getBoolean(R.styleable.StickerView_showIcons, false);
            showBorder = a.getBoolean(R.styleable.StickerView_showBorder, false);
            accentColor = a.getColor(R.styleable.StickerView_accentColor, Color.GRAY);
            dashColor = a.getColor(R.styleable.StickerView_dashColor, Color.GREEN);

            borderPaint.setAntiAlias(true);
            borderPaint.setStrokeWidth(3);
            borderPaint.setColor(a.getColor(R.styleable.StickerView_borderColor, Color.BLACK));
            borderPaint.setAlpha(a.getInteger(R.styleable.StickerView_borderAlpha, 128));

            iconPaint.setAntiAlias(true);
            iconPaint.setStrokeWidth(3);
            iconPaint.setColor(a.getColor(R.styleable.StickerView_iconColor, Color.BLACK));
            iconPaint.setAlpha(a.getInteger(R.styleable.StickerView_borderAlpha, 128));

            auxiliaryLinePaint.setAntiAlias(true);
            auxiliaryLinePaint.setStrokeWidth(3);
            auxiliaryLinePaint.setColor(accentColor);
            auxiliaryLinePaint.setAlpha(a.getInteger(R.styleable.StickerView_borderAlpha, 128));

            configDefaultIcons();
        } finally {
            if (a != null) {
                a.recycle();
            }
        }

        updateIcons();

        dp = getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        dotPaint.setColor(0x12FFFFFF);
        dotPaint.setStrokeCap(Paint.Cap.ROUND);
        dotPaint.setStrokeWidth(2 * dp);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(1.5f * dp);
        outlinePaint.setColor(accentColor);
        handleFillPaint.setColor(Color.WHITE);
        handleStrokePaint.setStyle(Paint.Style.STROKE);
        handleStrokePaint.setStrokeWidth(2 * dp);
        handleStrokePaint.setColor(accentColor);
        cropDimPaint.setColor(0x94000000);
        cropLinePaint.setStyle(Paint.Style.STROKE);
        cropLinePaint.setStrokeWidth(1 * dp);
        cropLinePaint.setColor(0xD9FFFFFF);
        cropGuidePaint.setStyle(Paint.Style.STROKE);
        cropGuidePaint.setStrokeWidth(1 * dp);
        cropGuidePaint.setColor(0x59FFFFFF);
        cropBracketPaint.setStyle(Paint.Style.STROKE);
        cropBracketPaint.setStrokeWidth(4 * dp);
        cropBracketPaint.setStrokeCap(Paint.Cap.SQUARE);
        cropBracketPaint.setColor(Color.WHITE);
        pillPaint.setColor(0xE0121214);
        pillTextPaint.setColor(0xFFC9C9CE);
        pillTextPaint.setTextSize(12 * dp);
        pillTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pillTextPaint.setFontFeatureSettings("tnum");
    }

    public void setDecorator(@Nullable StickerDecorator decorator) {
        this.decorator = decorator;
        invalidate();
    }

    /** Off while drawing: the selection keeps its outline but loses its handles and readout. */
    public void setShowHandles(boolean show) {
        showHandles = show;
        invalidate();
    }

    public void setShowReadout(boolean show) {
        showReadout = show;
        invalidate();
    }

    public void configDefaultIcons() {
        // Selection: every corner scales; the handle above the image rotates it.
        icons.clear();
        for (int corner : new int[]{BitmapStickerIcon.LEFT_TOP, BitmapStickerIcon.RIGHT_TOP,
                BitmapStickerIcon.LEFT_BOTTOM, BitmapStickerIcon.RIGHT_BOTTOM}) {
            BitmapStickerIcon handle = new BitmapStickerIcon(new ColorDrawable(Color.TRANSPARENT), corner);
            handle.setIconEvent(new ZoomIconEvent());
            icons.add(handle);
        }
        BitmapStickerIcon rotate = new BitmapStickerIcon(new ColorDrawable(Color.TRANSPARENT), BitmapStickerIcon.TOP_ROTATE);
        rotate.setIconEvent(new RotateIconEvent());
        icons.add(rotate);
        defaultIcons.clear();
        defaultIcons.addAll(icons);

        // Crop: corners and edge midpoints move the crop rectangle.
        cropIcons.clear();
        for (int gravity : new int[]{BitmapStickerIcon.LEFT_TOP, BitmapStickerIcon.RIGHT_TOP,
                BitmapStickerIcon.LEFT_BOTTOM, BitmapStickerIcon.RIGHT_BOTTOM,
                BitmapStickerIcon.TOP_EDGE, BitmapStickerIcon.BOTTOM_EDGE,
                BitmapStickerIcon.LEFT_EDGE, BitmapStickerIcon.RIGHT_EDGE}) {
            BitmapStickerIcon handle = new BitmapStickerIcon(new ColorDrawable(Color.TRANSPARENT), gravity);
            handle.setIconEvent(new CropIconEvent(gravity));
            cropIcons.add(handle);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed) {
            stickerRect.left = left;
            stickerRect.top = top;
            stickerRect.right = right;
            stickerRect.bottom = bottom;
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        ImageLevels.INSTANCE.nextFrame();
        drawDotGrid(canvas);
        super.dispatchDraw(canvas);
        drawStickers(canvas);
    }

    /** Dots on a 24dp grid that pans and zooms with the board. */
    private void drawDotGrid(Canvas canvas) {
        float[] v = new float[9];
        canvasMatrix.getMatrix().getValues(v);
        float scale = Math.abs(v[Matrix.MSCALE_X]);
        if (scale <= 0) return;
        float step = 24 * dp * scale;
        while (step < 14 * dp) step *= 2; // zoomed out: thin the grid rather than flood it
        while (step > 96 * dp) step /= 2;
        float startX = mod(v[Matrix.MTRANS_X], step);
        float startY = mod(v[Matrix.MTRANS_Y], step);
        int cols = (int) (getWidth() / step) + 2;
        int rows = (int) (getHeight() / step) + 2;
        float[] pts = new float[cols * 2];
        for (int r = 0; r < rows; r++) {
            float y = startY + r * step;
            for (int c = 0; c < cols; c++) {
                pts[c * 2] = startX + c * step;
                pts[c * 2 + 1] = y;
            }
            canvas.drawPoints(pts, dotPaint);
        }
    }

    private static float mod(float a, float b) {
        float m = a % b;
        return m < 0 ? m + b : m;
    }

    protected void drawStickers(Canvas canvas) {
        boolean cropping = isCropActive && handlingSticker != null && !isLocked;
        for (int i = 0; i < stickers.size(); i++) {
            Sticker sticker = stickers.get(i);
            if (sticker == null || !sticker.isVisible()) continue;
            if (cropping && sticker == handlingSticker && sticker instanceof DrawableSticker) {
                // Show what's outside the crop too, so it can be brought back in; the overlay dims it.
                ((DrawableSticker) sticker).drawUncropped(canvas);
            } else {
                sticker.draw(canvas);
            }
            if (decorator != null) decorator.afterSticker(canvas, sticker);
        }
        if (decorator != null) decorator.afterStickers(canvas);

        if (handlingSticker == null || isLocked || !handlingSticker.isVisible() || !(showBorder || showIcons)) {
            return;
        }

        // Corners of the visible (cropped) part, in world and in screen coordinates.
        getStickerPointsCropped(handlingSticker, bitmapPoints);
        System.arraycopy(bitmapPoints, 0, screenPoints, 0, 8);
        canvasMatrix.getMatrix().mapPoints(screenPoints);

        if (cropping) {
            drawCropOverlay(canvas);
        } else {
            drawSelection(canvas);
        }

        if (showIcons) {
            float rotation = StickerMath.calculateRotation(bitmapPoints[6], bitmapPoints[7], bitmapPoints[4], bitmapPoints[5]);
            for (BitmapStickerIcon icon : activeIcons.get()) {
                float[] at = iconPosition(icon.getPosition());
                if (at != null) configIconMatrix(icon, at[0], at[1], rotation);
            }
        }
    }

    /** Where a handle sits, in world coordinates; null if it has no place. */
    @Nullable
    private float[] iconPosition(int position) {
        float[] p = bitmapPoints; // left-top, right-top, left-bottom, right-bottom
        switch (position) {
            case BitmapStickerIcon.LEFT_TOP: return new float[]{p[0], p[1]};
            case BitmapStickerIcon.RIGHT_TOP: return new float[]{p[2], p[3]};
            case BitmapStickerIcon.LEFT_BOTTOM: return new float[]{p[4], p[5]};
            case BitmapStickerIcon.RIGHT_BOTTOM: return new float[]{p[6], p[7]};
            case BitmapStickerIcon.TOP_EDGE: return new float[]{(p[0] + p[2]) / 2, (p[1] + p[3]) / 2};
            case BitmapStickerIcon.BOTTOM_EDGE: return new float[]{(p[4] + p[6]) / 2, (p[5] + p[7]) / 2};
            case BitmapStickerIcon.LEFT_EDGE: return new float[]{(p[0] + p[4]) / 2, (p[1] + p[5]) / 2};
            case BitmapStickerIcon.RIGHT_EDGE: return new float[]{(p[2] + p[6]) / 2, (p[3] + p[7]) / 2};
            case BitmapStickerIcon.TOP_ROTATE: {
                float[] s = rotateHandleScreen();
                Matrix inv = new Matrix();
                canvasMatrix.invert(inv);
                inv.mapPoints(s);
                return s;
            }
            default: return null;
        }
    }

    /** The rotate handle: 36dp out from the middle of the top edge, away from the center. */
    private float[] rotateHandleScreen() {
        float[] q = screenPoints;
        float mx = (q[0] + q[2]) / 2, my = (q[1] + q[3]) / 2;
        float cx = (q[0] + q[2] + q[4] + q[6]) / 4, cy = (q[1] + q[3] + q[5] + q[7]) / 4;
        float dx = mx - cx, dy = my - cy;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1e-3f) { dx = 0; dy = -1; len = 1; }
        return new float[]{mx + dx / len * 36 * dp, my + dy / len * 36 * dp};
    }

    private void drawSelection(Canvas canvas) {
        float[] q = screenPoints;
        quad(q);
        canvas.drawPath(scratchPath, outlinePaint);
        if (!showIcons || !showHandles) return;

        float[] r = rotateHandleScreen();
        canvas.drawLine((q[0] + q[2]) / 2, (q[1] + q[3]) / 2, r[0], r[1], outlinePaint);
        drawHandle(canvas, r[0], r[1]);
        for (int i = 0; i < 8; i += 2) drawHandle(canvas, q[i], q[i + 1]);

        if (showReadout) {
            RectF cropped = handlingSticker.getCroppedBounds();
            float scale = handlingSticker.getCurrentScale();
            int w = Math.round(cropped.width() * scale);
            int h = Math.round(cropped.height() * scale);
            int angle = Math.round(handlingSticker.getCurrentAngle());
            String text = w + " × " + h + (angle == 0 ? "" : " · " + (angle < 0 ? "−" + -angle : String.valueOf(angle)) + "°");
            drawPillBelow(canvas, text);
        }
    }

    /** Sets scratchPath to the quadrilateral of 4 corners given as left-top, right-top, left-bottom, right-bottom. */
    private void quad(float[] q) {
        scratchPath.reset();
        scratchPath.moveTo(q[0], q[1]);
        scratchPath.lineTo(q[2], q[3]);
        scratchPath.lineTo(q[6], q[7]);
        scratchPath.lineTo(q[4], q[5]);
        scratchPath.close();
    }

    private void drawHandle(Canvas canvas, float x, float y) {
        float radius = 7 * dp;
        canvas.drawCircle(x, y, radius, handleFillPaint);
        canvas.drawCircle(x, y, radius - 1 * dp, handleStrokePaint);
    }

    private void drawCropOverlay(Canvas canvas) {
        float[] q = screenPoints;
        // Dim everything but the crop.
        quad(q);
        scratchPath.addRect(0, 0, getWidth(), getHeight(), Path.Direction.CW);
        scratchPath.setFillType(Path.FillType.EVEN_ODD);
        canvas.drawPath(scratchPath, cropDimPaint);
        scratchPath.setFillType(Path.FillType.WINDING);

        // Outline and rule-of-thirds guides.
        quad(q);
        canvas.drawPath(scratchPath, cropLinePaint);
        for (int k = 1; k <= 2; k++) {
            float t = k / 3f;
            canvas.drawLine(lerp(q[0], q[2], t), lerp(q[1], q[3], t), lerp(q[4], q[6], t), lerp(q[5], q[7], t), cropGuidePaint);
            canvas.drawLine(lerp(q[0], q[4], t), lerp(q[1], q[5], t), lerp(q[2], q[6], t), lerp(q[3], q[7], t), cropGuidePaint);
        }

        // Corner brackets and edge bars.
        float arm = 20 * dp;
        drawBracket(canvas, q[0], q[1], q[2], q[3], q[4], q[5], arm);
        drawBracket(canvas, q[2], q[3], q[0], q[1], q[6], q[7], arm);
        drawBracket(canvas, q[4], q[5], q[6], q[7], q[0], q[1], arm);
        drawBracket(canvas, q[6], q[7], q[4], q[5], q[2], q[3], arm);
        float bar = 14 * dp;
        drawEdgeBar(canvas, q[0], q[1], q[2], q[3], bar);
        drawEdgeBar(canvas, q[4], q[5], q[6], q[7], bar);
        drawEdgeBar(canvas, q[0], q[1], q[4], q[5], bar);
        drawEdgeBar(canvas, q[2], q[3], q[6], q[7], bar);

        if (showReadout) {
            RectF c = handlingSticker.getCroppedBounds();
            int w = Math.round(c.width());
            int h = Math.round(c.height());
            drawPillBelow(canvas, w + " × " + h + " · " + ratioLabel(w, h));
        }
    }

    private void drawBracket(Canvas canvas, float x, float y, float ax, float ay, float bx, float by, float arm) {
        float la = (float) Math.hypot(ax - x, ay - y), lb = (float) Math.hypot(bx - x, by - y);
        if (la < 1 || lb < 1) return;
        float a = Math.min(arm, la / 2), b = Math.min(arm, lb / 2);
        scratchPath.reset();
        scratchPath.moveTo(x + (ax - x) / la * a, y + (ay - y) / la * a);
        scratchPath.lineTo(x, y);
        scratchPath.lineTo(x + (bx - x) / lb * b, y + (by - y) / lb * b);
        canvas.drawPath(scratchPath, cropBracketPaint);
    }

    private void drawEdgeBar(Canvas canvas, float x1, float y1, float x2, float y2, float half) {
        float len = (float) Math.hypot(x2 - x1, y2 - y1);
        if (len < 4 * half) return;
        float mx = (x1 + x2) / 2, my = (y1 + y2) / 2;
        float ux = (x2 - x1) / len, uy = (y2 - y1) / len;
        canvas.drawLine(mx - ux * half, my - uy * half, mx + ux * half, my + uy * half, cropBracketPaint);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** The matching common ratio, e.g. "4:3", else the ratio as a decimal. */
    static String ratioLabel(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        int[][] common = {{1, 1}, {4, 3}, {3, 4}, {3, 2}, {2, 3}, {16, 9}, {9, 16}, {5, 4}, {4, 5}, {2, 1}, {1, 2}};
        double r = (double) w / h;
        for (int[] c : common) {
            if (Math.abs(r - (double) c[0] / c[1]) < 0.01) return c[0] + ":" + c[1];
        }
        return String.format(java.util.Locale.US, "%.2f:1", r);
    }

    /** A rounded label centered under the selection. */
    private void drawPillBelow(Canvas canvas, String text) {
        float[] q = screenPoints;
        float bottom = Math.max(Math.max(q[1], q[3]), Math.max(q[5], q[7]));
        float cx = (q[0] + q[2] + q[4] + q[6]) / 4;
        float padX = 10 * dp, h = 24 * dp;
        float w = pillTextPaint.measureText(text) + 2 * padX;
        float top = Math.min(bottom + 18 * dp, getHeight() - h - 8 * dp);
        float left = Math.max(8 * dp, Math.min(cx - w / 2, getWidth() - w - 8 * dp));
        canvas.drawRoundRect(left, top, left + w, top + h, 8 * dp, 8 * dp, pillPaint);
        Paint.FontMetrics fm = pillTextPaint.getFontMetrics();
        canvas.drawText(text, left + padX, top + h / 2 - (fm.ascent + fm.descent) / 2, pillTextPaint);
    }

    private float roundOff(float rotation) {
        return Math.round(rotation * 100f) / 100f;
    }

    public static float midValue(float n1, float n2) {
        return n1 / 2 + n2 / 2 + (n1 % 2 + n2 % 2) / 2;
    }

    protected void configIconMatrix(@NonNull BitmapStickerIcon icon, float x, float y, float rotation) {
        icon.setX(x);
        icon.setY(y);
        icon.getMatrix().reset();

        icon.getMatrix().postRotate(rotation, icon.getWidth() / 2f, icon.getHeight() / 2f);
        icon.getMatrix().postTranslate(x - icon.getWidth() / 2f, y - icon.getHeight() / 2f);
        icon.setCanvasMatrix(canvasMatrix.getMatrix());
        Matrix a = new Matrix();
        canvasMatrix.invert(a);
        icon.setIconRadius(a.mapRadius(24 * dp)); // touch target, in world units
        icon.recalcFinalMatrix();
    }

    public void detectIconGesture(@NotNull MotionEvent event) {
        gestureDetector.onTouchEvent(event);
    }

    public void showCurrentSticker() {
        handlingSticker.setVisible(true);
    }

    public void hideCurrentSticker() {
        handlingSticker.setVisible(false);
    }

    @NonNull
    public StickerView layoutSticker(@NonNull Sticker sticker) {
        return layoutSticker(sticker, Sticker.Position.CENTER);
    }

    public StickerView layoutSticker(@NonNull final Sticker sticker,
                                     final @Sticker.Position int position) {
        if (ViewCompat.isLaidOut(this)) {
            layoutStickerImmediately(sticker, position);
        } else {
            post(() -> layoutStickerImmediately(sticker, position));
        }
        return this;
    }

    private PointF getScaledSize(Sticker sticker) {
        float screenX = 0;
        float screenY = 0;
        float temp[] = {sticker.getWidth(), sticker.getHeight()};
        sticker.getFinalMatrix().mapVectors(temp);
        float sw = temp[0];
        float sh = temp[1];
        return new PointF(sw, sh);
    }

    protected void layoutStickerImmediately(@NonNull Sticker sticker, @Sticker.Position int position) {
        sticker.getMatrix().reset();
        sticker.recalcFinalMatrix();

        // Images keep their full pixel size, so a large one would land far bigger than the
        // screen. Shrink it on the canvas (not its pixels) to fit the view; never enlarge.
        PointF scaled = getScaledSize(sticker);
        float fit = Math.min(1f, Math.min(
                FIT_TO_VIEW_FRACTION * getWidth() / Math.abs(scaled.x),
                FIT_TO_VIEW_FRACTION * getHeight() / Math.abs(scaled.y)));
        sticker.getMatrix().setScale(fit, fit);
        sticker.recalcFinalMatrix();

        setStickerPosition(sticker, position);

        setHandlingSticker(sticker);
    }

    protected void setStickerPosition(@NonNull Sticker sticker, @Sticker.Position int position) {
        PointF scaled = getScaledSize(sticker);
        float screenX, screenY;

        if ((position & Sticker.Position.TOP) > 0) {
            screenY = 0f;
        } else if ((position & Sticker.Position.BOTTOM) > 0) {
            screenY = getHeight() - scaled.y;
        } else {
            screenY = (getHeight() / 2f) - (scaled.y / 2f);
        }
        if ((position & Sticker.Position.LEFT) > 0) {
            screenX = 0f;
        } else if ((position & Sticker.Position.RIGHT) > 0) {
            screenX = getWidth() - scaled.x;
        } else {
            screenX = (getWidth() / 2f) - (scaled.x / 2f);
        }

        // Screen position -> world position, then move the sticker there keeping its scale.
        float[] temp2 = {screenX, screenY};
        Matrix a = new Matrix();
        canvasMatrix.invert(a);
        a.mapPoints(temp2);
        float[] values = new float[9];
        sticker.getMatrix().getValues(values);
        sticker.getMatrix().postTranslate(temp2[0] - values[Matrix.MTRANS_X], temp2[1] - values[Matrix.MTRANS_Y]);
        sticker.recalcFinalMatrix();
    }

    public Sticker getHandlingSticker() {
        return handlingSticker;
    }

    public void setHandlingSticker(Sticker sticker) {
        handlingSticker = sticker;
        invalidate();
    }

    @NonNull
    public float[] getStickerPoints(@Nullable Sticker sticker) {
        float[] points = new float[8];
        getStickerPoints(sticker, points);
        return points;
    }

    public void getStickerPoints(@Nullable Sticker sticker, @NonNull float[] dst) {
        if (sticker == null) {
            Arrays.fill(dst, 0);
            return;
        }
        sticker.getBoundPoints(bounds);
        sticker.getMappedPointsPre(dst, bounds);
    }

    public void getStickerPointsCropped(@Nullable Sticker sticker, @NonNull float[] dst) {
        if (sticker == null) {
            Arrays.fill(dst, 0);
            return;
        }
        sticker.getCroppedBoundPoints(bounds);
        sticker.getMappedPointsPre(dst, bounds);
    }

    public int getStickerCount() {
        return stickers.size();
    }

    public boolean isNoneSticker() {
        return getStickerCount() == 0;
    }

    public boolean getIsLocked() {
        return isLocked;
    }

    @NonNull
    public StickerView setIsLocked(boolean isLocked) {
        this.isLocked = isLocked;
        invalidate();
        return this;
    }

    public boolean isRotationEnabled() {
        return rotationEnabled;
    }

    @NonNull
    public StickerView setRotationEnabled(boolean rotationEnabled) {
        this.rotationEnabled = rotationEnabled;
        invalidate();
        return this;
    }

    public boolean isMustLockToPan() {
        return mustLockToPan;
    }

    public boolean isCropActive() {
        return isCropActive;
    }

    @NonNull
    public StickerView setCropActive(boolean cropActive) {
        this.isCropActive = cropActive;
        updateIcons();
        invalidate();
        return this;
    }

    @NonNull
    public StickerView setMustLockToPan(boolean mustLockToPan) {
        this.mustLockToPan = mustLockToPan;
        invalidate();
        return this;
    }

    public boolean isConstrained() {
        return constrained;
    }

    @NonNull
    public StickerView setConstrained(boolean constrained) {
        this.constrained = constrained;
        postInvalidate();
        return this;
    }

    @Nullable
    public Sticker getCurrentSticker() {
        return handlingSticker;
    }

    @NonNull
    public List<BitmapStickerIcon> getDefaultIcons() {
        return defaultIcons;
    }

    @NonNull
    public List<BitmapStickerIcon> getIcons() {
        return icons;
    }

    public void setIcons(@NonNull List<BitmapStickerIcon> icons) {
        this.icons.clear();
        this.icons.addAll(icons);
        updateIcons();
        invalidate();
    }

    private void updateIcons() {
        this.currentIcon = null;
        if (isCropActive) {
            setActiveIcons(cropIcons);
        } else {
            setActiveIcons(icons);
        }
    }
    public interface OnStickerOperationListener {
        void onStickerAdded(@NonNull Sticker sticker, int position);

        void onStickerClicked(@NonNull Sticker sticker);

        void onStickerDeleted(@NonNull Sticker sticker);

        void onStickerDragFinished(@NonNull Sticker sticker);

        void onStickerTouchedDown(@NonNull Sticker sticker);

        void onStickerZoomFinished(@NonNull Sticker sticker);

        void onStickerFlipped(@NonNull Sticker sticker);

        void onStickerDoubleTapped(@NonNull Sticker sticker);

        void onStickerMoved(@NonNull Sticker sticker);

        void onInvalidateView();
    }

    public interface OnStickerAreaTouchListener {
        void onStickerAreaTouch();
    }

//    public void setOnStickerAreaTouchListener(OnStickerAreaTouchListener onStickerAreaTouchListener) {
//        this.onStickerAreaTouchListener = onStickerAreaTouchListener;
//    }

    public int getCurrentMode() {
        return currentMode;
    }

    public void setCurrentMode(int currentMode) {
        this.currentMode = currentMode;
    }

    public BitmapStickerIcon getCurrentIcon() {
        return currentIcon;
    }

    public void setCurrentIcon(BitmapStickerIcon currentIcon) {
        this.currentIcon = currentIcon;
    }

    public List<Sticker> getStickers() {
        return stickers;
    }

    public void setStickers(List<Sticker> stickers) {
        this.stickers = stickers;
        this.handlingSticker = null;
    }

    public ObservableMatrix getCanvasMatrix() {
        return canvasMatrix;
    }
    public void setCanvasMatrix(Matrix matrix) {
        canvasMatrix.setMatrix(matrix);
    }

    public void setGestureDetector(GestureListener gestureListener) {
        // HACK can't figure out how to get around this, some of the icon events require both a
        // Context and the ViewModel logic to work, but the ViewModel can't be put in the View and
        // the ViewModel can't hold references to views or contexts.
        gestureListener.setStickerView(this);
        gestureDetector = new GestureDetector(getContext(), gestureListener);
    }

    public ObservableField<List<BitmapStickerIcon>> getActiveIcons() {
        return activeIcons;
    }

    public void setActiveIcons(List<BitmapStickerIcon> activeIcons) {
        this.activeIcons.set(activeIcons);
    }
}
