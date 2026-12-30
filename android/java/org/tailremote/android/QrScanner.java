package org.tailremote.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

// The platform camera supplies luma frames. QR detection and link parsing run in Rust.
@SuppressWarnings("deprecation")
final class QrScanner extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final MainActivity activity;
    private final TextureView preview;
    private final Consumer<JSONObject> result;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Camera camera;
    private int cameraId;
    private boolean running;
    private boolean closed;
    private boolean imagePending;

    QrScanner(MainActivity activity, Consumer<JSONObject> result) {
        super(activity);
        this.activity = activity;
        this.result = result;
        setBackground(activity.box(MainActivity.SURFACE, MainActivity.LINE, 14));
        setClipToOutline(true);
        preview = new TextureView(activity);
        preview.setSurfaceTextureListener(this);
        addView(preview, new LayoutParams(-1, -1));
        View guide = new View(activity) {
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                float half = Math.min(getWidth(), getHeight()) * .34f;
                float x = getWidth() / 2f, y = getHeight() / 2f;
                if (half <= 0) return;
                paint.setColor(0x66000000);
                paint.setStyle(Paint.Style.FILL);
                canvas.save();
                canvas.clipOutRect(x - half, y - half, x + half, y + half);
                canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
                canvas.restore();
                paint.setColor(MainActivity.BLUE_LIGHT);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(activity.dp(2));
                canvas.drawRoundRect(new RectF(x - half, y - half, x + half, y + half),
                        activity.dp(8), activity.dp(8), paint);
            }
        };
        addView(guide, new LayoutParams(-1, -1));
    }

    void resume() {
        running = true;
        if (preview.isAvailable()) start(preview.getSurfaceTexture());
    }

    void pause() {
        running = false;
        ui.removeCallbacksAndMessages(null);
        release();
    }

    void shutdown() {
        closed = true;
        pause();
        worker.shutdownNow();
    }

    private void release() {
        Camera old = camera;
        camera = null;
        if (old != null) {
            try { old.setPreviewCallback(null); old.stopPreview(); }
            catch (RuntimeException ignored) {}
            finally { old.release(); }
        }
    }

    private void start(SurfaceTexture surface) {
        if (!running || closed || camera != null || surface == null) return;
        try {
            cameraId = rearCamera();
            camera = Camera.open(cameraId);
            if (camera == null) throw new IOException();
            Camera.Parameters params = camera.getParameters();
            Camera.Size selected = null;
            for (Camera.Size size : params.getSupportedPreviewSizes()) {
                int pixels = size.width * size.height;
                if (pixels <= 921_600 && (selected == null || pixels > selected.width * selected.height)) selected = size;
            }
            if (selected == null) throw new IOException();
            params.setPreviewSize(selected.width, selected.height);
            params.setPreviewFormat(android.graphics.ImageFormat.NV21);
            List<String> focus = params.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(params);
            camera.setPreviewTexture(surface);
            rotate();
            camera.startPreview();
            nextFrame(camera, selected.width, selected.height);
        } catch (IOException | RuntimeException e) {
            release();
            activity.toast(R.string.camera_error);
        }
    }

    private int rearCamera() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int id = 0; id < Camera.getNumberOfCameras(); id++) {
            Camera.getCameraInfo(id, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return id;
        }
        return 0;
    }

    void rotate() {
        if (camera == null) return;
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(cameraId, info);
        int rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
        int degrees = switch (rotation) {
            case Surface.ROTATION_90 -> 90;
            case Surface.ROTATION_180 -> 180;
            case Surface.ROTATION_270 -> 270;
            default -> 0;
        };
        int angle = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                ? (720 - info.orientation - degrees) % 360 : (info.orientation - degrees + 360) % 360;
        camera.setDisplayOrientation(angle);
    }

    private void nextFrame(Camera source, int width, int height) {
        if (camera != source || !running || closed) return;
        source.setOneShotPreviewCallback((pixels, active) -> {
            if (camera != active || closed || pixels == null) return;
            if (imagePending) {
                ui.postDelayed(() -> nextFrame(active, width, height), 220);
                return;
            }
            worker.execute(() -> {
                JSONObject endpoint = Core.scan(pixels, width, height);
                ui.post(() -> {
                    if (camera != active || closed || !running) return;
                    if (endpoint != null) result.accept(endpoint);
                    else ui.postDelayed(() -> nextFrame(active, width, height), 180);
                });
            });
        });
    }

    void decodeImage(Uri uri) {
        if (closed || imagePending) return;
        imagePending = true;
        worker.execute(() -> {
            JSONObject endpoint = null;
            try { endpoint = readImage(uri); }
            catch (IOException | RuntimeException ignored) {}
            JSONObject found = endpoint;
            ui.post(() -> {
                imagePending = false;
                if (!closed) result.accept(found);
            });
        });
    }

    private JSONObject readImage(Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        if (options.outWidth < 21 || options.outHeight < 21) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1200) options.inSampleSize *= 2;
        Bitmap bitmap;
        try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(input, null, options);
        }
        if (bitmap == null) return null;
        try {
            int width = bitmap.getWidth(), height = bitmap.getHeight();
            if (width > 1200 || height > 1200) return null;
            int[] row = new int[width];
            byte[] luma = new byte[width * height];
            for (int y = 0; y < height; y++) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1);
                for (int x = 0; x < width; x++) {
                    int c = row[x];
                    int grey = ((c >> 16 & 255) * 77 + (c >> 8 & 255) * 150 + (c & 255) * 29) >> 8;
                    int alpha = c >>> 24;
                    luma[y * width + x] = (byte) ((grey * alpha + 255 * (255 - alpha)) / 255);
                }
            }
            return Core.scan(luma, width, height);
        } finally {
            bitmap.recycle();
        }
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) { start(surface); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { release(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
}
