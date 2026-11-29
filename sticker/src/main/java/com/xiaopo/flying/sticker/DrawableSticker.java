package com.xiaopo.flying.sticker;

import android.content.res.Resources;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import androidx.annotation.IntRange;
import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;

/**
 * An image on the board. It draws from its {@link BoardImage}'s levels of detail, picking the
 * level that matches how large it is on screen, and skips drawing when it's off screen.
 *
 * @author wupanjie
 */
public class DrawableSticker extends Sticker {
    private BoardImage image;
    private Drawable previewDrawable;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF dst = new RectF();
    private final RectF shown = new RectF();

    public DrawableSticker(@NonNull BoardImage image) {
        this.image = image;
        this.realBounds = new Rect(0, 0, getWidth(), getHeight());
        this.croppedBounds = new RectF(this.realBounds);
    }

    public DrawableSticker(DrawableSticker other) {
        super(other);
        // Same image: share its bytes and decoded levels.
        this.image = other.image;
        this.paint.setAlpha(other.paint.getAlpha());
    }

    @NonNull
    public BoardImage getImage() {
        return image;
    }

    public boolean isCropped() {
        return (croppedBounds.left != realBounds.left
                || croppedBounds.top != realBounds.top
                || croppedBounds.right != realBounds.right
                || croppedBounds.bottom != realBounds.bottom);
    }

    /** Trims the image to its crop for good. Decodes the image at full size: slow. */
    public void cropDestructively(Resources resources) {
        if (!isCropped()) {
            return;
        }
        Bitmap full = ImageCodec.INSTANCE.decode(image.getBytes(), image.levelSize(0));
        if (full == null) {
            return;
        }
        Bitmap cropped = Bitmap.createBitmap(full,
                (int)croppedBounds.left,
                (int)croppedBounds.top,
                (int)(croppedBounds.right - croppedBounds.left),
                (int)(croppedBounds.bottom - croppedBounds.top));

        float dx = (croppedBounds.left - (float)realBounds.left);
        float dy = (croppedBounds.top - (float)realBounds.top);
        float[] a = {dx, dy};
        this.getMatrix().mapVectors(a);
        this.getMatrix().postTranslate(a[0], a[1]);

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        cropped.compress(Bitmap.CompressFormat.PNG, 100, stream);
        byte[] png = stream.toByteArray();
        this.image = BoardImage.Companion.fromBitmap(cropped, png, StickerViewSerializer.Companion.sha256(png));
        this.previewDrawable = null;
        this.realBounds = new Rect(0, 0, getWidth(), getHeight());
        this.croppedBounds = new RectF(this.realBounds);
        this.recalcFinalMatrix();
    }

    /** The preview bitmap, as a drawable (for colour sampling and the like). */
    @NonNull
    @Override
    public Drawable getDrawable() {
        if (previewDrawable == null) previewDrawable = new BitmapDrawable((Resources) null, image.getPreview());
        return previewDrawable;
    }

    @Override
    public DrawableSticker setDrawable(@NonNull Drawable drawable) {
        throw new UnsupportedOperationException("An image sticker's picture comes from its BoardImage");
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        drawImage(canvas, true, false);
    }

    /**
     * Draws the whole image, ignoring the crop (for crop mode, where the overlay dims the part
     * outside the crop).
     */
    public void drawUncropped(@NonNull Canvas canvas) {
        drawImage(canvas, false, false);
    }

    /** Draws at the sharpness the canvas needs, decoding it now if it isn't ready (for export). */
    public void drawSharp(@NonNull Canvas canvas) {
        drawImage(canvas, true, true);
    }

    private void drawImage(@NonNull Canvas canvas, boolean crop, boolean now) {
        Matrix m = getFinalMatrix();
        canvas.save();
        canvas.concat(m);
        if (crop) shown.set(croppedBounds); else shown.set(realBounds);
        //noinspection deprecation: quickReject(RectF) is API 30+
        if (canvas.quickReject(shown, Canvas.EdgeType.AA)) {
            canvas.restore(); // off screen: don't draw, and don't load sharper levels for it
            return;
        }
        if (crop) canvas.clipRect(croppedBounds);
        float scale = m.mapRadius(1f);
        Bitmap bitmap = now ? image.bitmapNow(scale) : image.bitmapFor(scale);
        dst.set(realBounds);
        canvas.drawBitmap(bitmap, null, dst, paint);
        canvas.restore();
    }

    @NonNull
    @Override
    public DrawableSticker setAlpha(@IntRange(from = 0, to = 255) int alpha) {
        paint.setAlpha(alpha);
        return this;
    }

    @Override
    public int getWidth() {
        return image.getWidth();
    }

    @Override
    public int getHeight() {
        return image.getHeight();
    }

    public byte[] getBitmapCache() {
        return image.getBytes();
    }

    public String getSha256() {
        return image.getSha256();
    }
}
