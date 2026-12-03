package com.hondadash.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 本田 PXC 媒体配置（命令 16）的解析与回包计算，抽成纯函数便于单测。
 *
 * <p>线上格式（小端，长度可变，抓包来自 iOS 端 App/PxcConnection.swift 的 captureConfiguration）：
 * <pre>
 *   0  u16 仪表上报宽度
 *   2  u16 仪表上报高度
 *   4  u32 参考帧率（可能为 0 / 缺省）
 *   8  u32 编码字段（0 视为 2）
 *   29 u8  扩展位（仅在长度 ≥30 时存在）
 * </pre>
 * 回包（命令 17）是 9 字节：u32 编码字段 + u16 宽 + u16 高 + u8 扩展位。
 */
public final class HondaMedia {
    private HondaMedia() {}

    public record Negotiated(int width, int height, int fps, int encoder, byte extension) {}

    /** 编码安全框：单个方向最多 1280（长边按方向取），超出就等比缩小，绝不单轴裁剪。 */
    private static final int LONG_EDGE = 1280, SHORT_EDGE = 720;

    public static Negotiated parse(byte[] payload) {
        if (payload == null || payload.length < 4) throw new IllegalArgumentException("仪表媒体配置缺少完整尺寸");
        ByteBuffer body = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int reportedWidth = body.getShort() & 0xffff;
        int reportedHeight = body.getShort() & 0xffff;
        if (reportedWidth < 240 || reportedWidth > 1920 || reportedHeight < 240 || reportedHeight > 1920)
            throw new IllegalArgumentException("仪表媒体尺寸超出安全范围：" + reportedWidth + "×" + reportedHeight);
        int reportedFps = payload.length >= 8 ? body.getInt(4) : 0;
        int fps = reportedFps >= 1 && reportedFps <= 60 ? reportedFps : 30;
        int encoder = payload.length >= 12 ? body.getInt(8) : 2;
        if (encoder == 0) encoder = 2;
        byte extension = payload.length >= 30 ? payload[29] : 0;

        // 偶数对齐
        int width = reportedWidth & ~1;
        int height = reportedHeight % 2 == 0 ? reportedHeight : reportedHeight + 1;

        // 自适应：默认就用仪表上报的尺寸。只有超出编码安全框才等比缩小，
        // 单轴裁剪/固定上限会让横屏仪表被压成方块、竖屏仪表被压扁。
        int boxWidth = reportedWidth >= reportedHeight ? LONG_EDGE : SHORT_EDGE;
        int boxHeight = reportedWidth >= reportedHeight ? SHORT_EDGE : LONG_EDGE;
        double scale = Math.min(1.0, Math.min((double) boxWidth / width, (double) boxHeight / height));
        if (scale < 1.0) {
            width = Math.max(64, (int) Math.round(width * scale) & ~1);
            height = Math.max(64, (int) Math.round(height * scale) & ~1);
        }
        return new Negotiated(width, height, fps, encoder, extension);
    }

    public static byte[] response(Negotiated negotiated) {
        return ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(negotiated.encoder())
                .putShort((short) negotiated.width())
                .putShort((short) negotiated.height())
                .put(negotiated.extension())
                .array();
    }
}
