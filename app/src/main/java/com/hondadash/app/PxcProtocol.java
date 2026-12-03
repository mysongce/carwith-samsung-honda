package com.hondadash.app;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * 本田 PXC（EasyConn）线格式，按 iOS 端 CarWithin-wuyang 的 TailingProtocol 复刻。
 *
 * <ul>
 *   <li>控制帧：{@code u32 command | u32 size | u32 command^size | u32 reserved} + JSON，
 *       size 含 16 字节头；</li>
 *   <li>配套帧（媒体/视频）：{@code u16 command | u16 size | u32 token} + payload。</li>
 * </ul>
 */
public final class PxcProtocol {
    private PxcProtocol() {}

    public record Message(int command, byte[] payload) {}

    public record Auxiliary(int command, int token, byte[] payload) {}

    public static Auxiliary readAuxiliary(InputStream in) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(exact(in, 8)).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getShort() & 65535, size = b.getShort() & 65535, token = b.getInt();
        if (size > 8192) throw new IOException("配套帧超出支持长度");
        return new Auxiliary(command, token, exact(in, size));
    }

    public static byte[] auxiliary(int command, int token, byte[] payload) {
        int size = payload == null ? 0 : payload.length;
        if (size > 8192) throw new IllegalArgumentException("配套帧过长");
        ByteBuffer b = ByteBuffer.allocate(8 + size).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) command).putShort((short) size).putInt(token);
        if (size > 0) b.put(payload);
        return b.array();
    }

    public static byte[] message(int command, String json) {
        byte[] payload = json == null ? new byte[0] : json.getBytes(StandardCharsets.UTF_8);
        int size = 16 + payload.length;
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).putInt(command).putInt(size)
                .putInt(command ^ size).putInt(0).put(payload).array();
    }

    public static Message read(InputStream in) throws IOException {
        return read(in, false);
    }

    /** @param allowInstrumentTag 仪表侧的控制帧可能带非 0 的 reserved 字段。 */
    public static Message read(InputStream in, boolean allowInstrumentTag) throws IOException {
        byte[] h = exact(in, 16);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getInt(), size = b.getInt(), check = b.getInt(), reserved = b.getInt();
        if (size < 16 || size > 65536 || check != (command ^ size) || (!allowInstrumentTag && reserved != 0))
            throw new IOException("PXC 控制帧格式不匹配，命令 0x" + Integer.toHexString(command));
        return new Message(command, exact(in, size - 16));
    }

    public static byte[] exact(InputStream in, int size) throws IOException {
        byte[] b = new byte[size];
        int offset = 0;
        while (offset < size) {
            int n = in.read(b, offset, size - offset);
            if (n < 0) throw new EOFException("连接已关闭");
            offset += n;
        }
        return b;
    }
}
