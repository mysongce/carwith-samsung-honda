package com.hondadash.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * 本田仪表投屏会话：PXC 握手与媒体协商 → 建 H.264 编码器 → 逐帧编码并等仪表拉取。
 *
 * <p>编码优先走 OpenGL → 编码器 Surface（省掉 CPU 的 RGB→YUV），失败自动回退 YUV 输入。
 * 尺寸以仪表协商结果为准（{@link PxcConnection#mediaWidth()}），不是预设值。
 */
public final class MirrorSession {

    public interface Listener {
        void log(String message);
        void stats(String message);
        void finished();
        /** 仪表真正开始拉帧之后回报协商尺寸，用于自动学习。 */
        default void learned(int width, int height, String huid, String name) {}
    }

    public interface FrameSource {
        boolean draw(Canvas canvas, Paint paint, int frame);
        default boolean hasFreshFrame() { return true; }
        default boolean freshFrame() { return true; }
        default void submitted() {}
        default void layout(StreamProfile profile) {}
        default void close() {}
    }

    /** 仪表触摸回传（仪表 → 手机 → CarLife）。 */
    public interface TouchSink { void touch(int action, float x, float y); }

    private final android.content.Context context;
    private final Route route;
    private final Listener listener;
    private final StreamProfile profile;
    private final FrameSource source;
    private volatile boolean stopped;
    private volatile PxcConnection connection;
    private volatile TouchSink touchSink;

    public MirrorSession(android.content.Context context, Route route, StreamProfile profile,
                         FrameSource source, Listener listener, boolean calibration) {
        this.context = context.getApplicationContext();
        this.route = route;
        this.profile = profile;
        this.listener = listener;
        this.source = source != null ? source : (canvas, paint, frame) -> {
            // 测试图按实际画布等比缩放居中（协商尺寸可能与预设不同），竖屏仪表不拉伸
            int canvasWidth = canvas.getWidth(), canvasHeight = canvas.getHeight();
            if (calibration) {
                TestPattern.drawCalibration(canvas, paint);
                return true;
            }
            canvas.drawColor(android.graphics.Color.BLACK);
            float scale = Math.min(canvasWidth / 848f, canvasHeight / 480f);
            canvas.save();
            canvas.translate((canvasWidth - 848f * scale) / 2f, (canvasHeight - 480f * scale) / 2f);
            canvas.scale(scale, scale);
            TestPattern.draw(canvas, paint, frame, profile.fps());
            canvas.restore();
            return true;
        };
    }

    public void touchSink(TouchSink sink) { touchSink = sink; }

    public void stop() {
        stopped = true;
        PxcConnection current = connection;
        if (current != null) current.close();
    }

    public void run() {
        if (stopped) return;
        PxcConnection session = new PxcConnection(context, route, listener);
        session.touchSink((action, x, y) -> {
            TouchSink sink = touchSink;
            if (sink != null) sink.touch(action, x, y);
        });
        connection = session;

        MediaCodec codec = null;
        GpuEncoderSurface gpu = null;
        Bitmap bitmap = null;
        try {
            // 先协商，再按仪表要的实际尺寸建编码器（本田的尺寸是仪表说了算）
            session.start();
            int width = session.mediaWidth(), height = session.mediaHeight();
            int fps = Math.max(5, Math.min(30, session.mediaFps() > 0 ? session.mediaFps() : profile.fps()));
            StreamProfile canvasProfile = new StreamProfile(width, height, fps, profile.bitrate(), 0, 0, profile.scale());
            source.layout(canvasProfile);
            listener.log("输出 " + width + "×" + height + " / " + fps + "fps / " + profile.bitrate() / 1000 + "kbps Baseline");

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, profile.bitrate());
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
            if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            int level = StreamProfile.avcLevel(width, height, fps);
            format.setInteger(MediaFormat.KEY_LEVEL,
                    level == 30 ? MediaCodecInfo.CodecProfileLevel.AVCLevel3
                            : level == 31 ? MediaCodecInfo.CodecProfileLevel.AVCLevel31
                            : MediaCodecInfo.CodecProfileLevel.AVCLevel4);
            String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
            try {
                if (name == null) throw new IllegalStateException("没有 Surface H.264 编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                gpu = new GpuEncoderSurface(codec.createInputSurface(), width, height);
                codec.start();
                listener.log("输入路径：OpenGL → 编码器 Surface");
            } catch (Exception e) {
                if (gpu != null) { gpu.close(); gpu = null; }
                if (codec != null) { codec.release(); codec = null; }
                listener.log("Surface 初始化不可用，回退 YUV 输入：" + e.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if (name == null) throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                codec.start();
            }
            if (Build.VERSION.SDK_INT >= 29) listener.log("编码器 " + name + "，硬件加速=" + codec.getCodecInfo().isHardwareAccelerated());

            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int[] rgb = gpu == null ? new int[width * height] : null;
            byte[] yRow = gpu == null ? new byte[width] : null;

            byte[] csd = new byte[0];
            ByteArrayOutputStream partial = new ByteArrayOutputStream();
            long partialPts = -1;
            boolean partialKey = false;
            int submitted = 0, sent = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long began = SystemClock.elapsedRealtime(), nextFrame = began, nextSync = began;
            long nextStats = began + 1000, lastStatsAt = began, lastSubmittedAt = -1, lastSent = 0;

            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                if (FramePacing.shouldSubmit(now, nextFrame, lastSubmittedAt, source.hasFreshFrame(), fps)) {
                    if (now >= nextSync) {
                        Bundle request = new Bundle();
                        request.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                        codec.setParameters(request);
                        nextSync = now + 1000;
                    }
                    int input = source.draw(canvas, paint, submitted) ? (gpu != null ? 0 : codec.dequeueInputBuffer(0)) : -1;
                    if (input >= 0) {
                        long pts = (now - began) * 1000;
                        if (gpu != null) {
                            gpu.submit(bitmap, pts, source.freshFrame());
                        } else {
                            bitmap.getPixels(rgb, 0, width, 0, 0, width, height);
                            Image image = codec.getInputImage(input);
                            if (image == null) throw new IllegalStateException("编码器未提供 YUV 输入图像，需适配此手机输入格式");
                            try {
                                writeYuv(image, rgb, width, height, yRow);
                            } finally {
                                image.close();
                            }
                            codec.queueInputBuffer(input, 0, width * height * 3 / 2, pts, 0);
                        }
                        submitted++;
                        source.submitted();
                        lastSubmittedAt = now;
                        nextFrame = FramePacing.nextDeadline(now, nextFrame, fps);
                    }
                }
                int output;
                while ((output = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual = codec.getOutputFormat();
                        csd = new byte[0];
                        for (String key : new String[]{"csd-0", "csd-1"}) {
                            if (actual.containsKey(key)) csd = Avc.join(csd, Avc.annexB(Avc.bytes(actual.getByteBuffer(key))));
                        }
                        continue;
                    }
                    if (output < 0) continue;
                    byte[] data;
                    try {
                        ByteBuffer buffer = codec.getOutputBuffer(output);
                        if (buffer == null || info.size == 0) continue;
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        data = Avc.bytes(buffer);
                    } finally {
                        codec.releaseOutputBuffer(output, false);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) { csd = Avc.annexB(data); continue; }
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    if (partial.size() > 0 && partialPts != info.presentationTimeUs)
                        throw new IllegalStateException("编码器分片 PTS 不一致");
                    partialPts = info.presentationTimeUs;
                    partialKey |= key;
                    partial.write(data, 0, data.length);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) continue;
                    data = Avc.annexB(partial.toByteArray());
                    partial.reset();
                    key = partialKey || Avc.hasNal(data, 5);
                    partialKey = false;
                    if (key && (!Avc.hasNal(data, 7) || !Avc.hasNal(data, 8))) data = Avc.join(csd, data);
                    if (key && (!Avc.hasNal(data, 7) || !Avc.hasNal(data, 8)))
                        throw new IllegalStateException("关键帧缺少 SPS/PPS");
                    if (stopped) break;
                    session.sendFrame(data);
                    sent++;
                    lastSent = SystemClock.elapsedRealtime();
                }
                if (now >= nextStats) {
                    long elapsed = Math.max(1, now - lastStatsAt);
                    listener.stats("投屏中 · " + String.format(Locale.US, "%.1f", sent * 1000.0 / elapsed) + " 帧/秒"
                            + (session.pushing() ? " · 主动推送" : " · 按请求发送")
                            + "\n编码 " + submitted + " 帧 · 已送 " + sent + " 帧");
                    lastStatsAt = now;
                    nextStats = now + 1000;
                }
                LockSupport.parkNanos(1_000_000);
            }
            listener.log("发送结束：编码 " + submitted + " 帧，仪表拉取 " + sent + " 帧"
                    + (lastSent > 0 ? "（最后一次 " + (SystemClock.elapsedRealtime() - lastSent) + "ms 前）" : ""));
        } catch (Exception e) {
            if (!stopped) listener.log("投屏失败：" + e.getClass().getSimpleName() + " / " + e.getMessage());
        } finally {
            session.close();
            connection = null;
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); }
            if (gpu != null) gpu.close();
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished();
        }
    }

    /** Bitmap → 编码器 YUV 输入（三平面，按 stride 写入）。 */
    private static void writeYuv(Image image, int[] rgb, int width, int height, byte[] yRow) {
        Image.Plane[] planes = image.getPlanes();
        if (planes.length != 3) throw new IllegalStateException("不是三平面 YUV420 图像");
        ByteBuffer y = planes[0].getBuffer(), u = planes[1].getBuffer(), v = planes[2].getBuffer();
        int y0 = y.position(), u0 = u.position(), v0 = v.position();
        int ys = planes[0].getRowStride(), yp = planes[0].getPixelStride();
        int us = planes[1].getRowStride(), up = planes[1].getPixelStride();
        int vs = planes[2].getRowStride(), vp = planes[2].getPixelStride();
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int color = rgb[row * width + col], r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
                byte luma = (byte) clamp(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                if (yp == 1) yRow[col] = luma;
                else y.put(y0 + row * ys + col * yp, luma);
                if ((row & 1) == 0 && (col & 1) == 0) {
                    int ar = 0, ag = 0, ab = 0;
                    for (int dy = 0; dy < 2; dy++)
                        for (int dx = 0; dx < 2; dx++) {
                            int p = rgb[(row + dy) * width + col + dx];
                            ar += (p >> 16) & 255;
                            ag += (p >> 8) & 255;
                            ab += p & 255;
                        }
                    ar /= 4;
                    ag /= 4;
                    ab /= 4;
                    u.put(u0 + (row / 2) * us + (col / 2) * up, (byte) clamp(((-38 * ar - 74 * ag + 112 * ab + 128) >> 8) + 128));
                    v.put(v0 + (row / 2) * vs + (col / 2) * vp, (byte) clamp(((112 * ar - 94 * ag - 18 * ab + 128) >> 8) + 128));
                }
            }
            if (yp == 1) {
                y.position(y0 + row * ys);
                y.put(yRow, 0, width);
            }
        }
    }

    private static int clamp(int n) { return Math.max(0, Math.min(255, n)); }
}
