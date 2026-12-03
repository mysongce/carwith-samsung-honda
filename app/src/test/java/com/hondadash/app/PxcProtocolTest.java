package com.hondadash.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

/** PXC（EasyConn）线格式：控制帧、配套帧与流式读取的边界。 */
public class PxcProtocolTest {

    private static byte[] hex(String text) {
        String clean = text.replace(" ", "");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    @Test public void controlFrameHeaderIsLittleEndianWithXorCheck() {
        byte[] frame = PxcProtocol.message(0x70000010, "{\"phoneType\":\"Android\"}");
        ByteBuffer b = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x70000010, b.getInt());
        assertEquals(frame.length, b.getInt());
        assertEquals(0x70000010 ^ frame.length, b.getInt());
        assertEquals(0, b.getInt());
    }

    @Test public void controlFrameRoundTripsIncludingNullPayload() throws Exception {
        PxcProtocol.Message empty = PxcProtocol.read(new ByteArrayInputStream(PxcProtocol.message(0x10011, null)));
        assertEquals(0x10011, empty.command());
        assertEquals(0, empty.payload().length);

        PxcProtocol.Message withBody = PxcProtocol.read(new ByteArrayInputStream(PxcProtocol.message(0x201c0, "{\"isOk\":true}")));
        assertEquals("{\"isOk\":true}", new String(withBody.payload(), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test public void coalescedControlFramesStaySeparate() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(PxcProtocol.message(0x20000, "{}"));
        stream.write(PxcProtocol.message(0x10000, null));
        InputStream in = new ByteArrayInputStream(stream.toByteArray());
        assertEquals(0x20000, PxcProtocol.read(in).command());
        assertEquals(0x10000, PxcProtocol.read(in).command());
    }

    @Test(expected = IOException.class)
    public void corruptLengthIsRejectedBeforeAllocating() throws Exception {
        byte[] frame = PxcProtocol.message(0x10000, null);
        frame[7] = 0x7f; // 篡改大小，XOR 校验对不上
        PxcProtocol.read(new ByteArrayInputStream(frame));
    }

    @Test(expected = EOFException.class)
    public void partialHeaderFails() throws Exception {
        PxcProtocol.read(new ByteArrayInputStream(new byte[10]));
    }

    @Test public void nonzeroReservedAllowedOnlyForInstrumentFrames() throws Exception {
        byte[] frame = PxcProtocol.message(0x10010, "{}");
        frame[12] = 1; // 仪表侧 reserved 非 0
        assertEquals(0x10010, PxcProtocol.read(new ByteArrayInputStream(frame), true).command());
        try {
            PxcProtocol.read(new ByteArrayInputStream(frame));
            throw new AssertionError("应拒绝非 0 reserved");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("格式不匹配"));
        }
    }

    @Test public void auxiliaryFrameCarriesVariablePayload() throws Exception {
        byte[] frame = PxcProtocol.auxiliary(17, 0x11223344, hex("02000000 e001 7002 05"));
        PxcProtocol.Auxiliary read = PxcProtocol.readAuxiliary(new ByteArrayInputStream(frame));
        assertEquals(17, read.command());
        assertEquals(0x11223344, read.token());
        assertArrayEquals(hex("02000000 e001 7002 05"), read.payload());
    }

    @Test public void auxiliaryWithEmptyPayloadHasEightByteHeader() {
        byte[] frame = PxcProtocol.auxiliary(113, 7, null);
        assertEquals(8, frame.length);
        ByteBuffer b = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(113, b.getShort() & 0xffff);
        assertEquals(0, b.getShort() & 0xffff);
        assertEquals(7, b.getInt());
    }

    @Test
    public void oversizedAuxiliaryPayloadRejected() {
        // 读侧：size 超过 8192 直接拒绝，避免一次分配巨量内存
        byte[] frame = new byte[8];
        ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).putShort((short) 16).putShort((short) 9000).putInt(0);
        try {
            PxcProtocol.readAuxiliary(new ByteArrayInputStream(frame));
            throw new AssertionError("应拒绝超长配套帧");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("超出支持长度"));
        }
    }

    @Test
    public void oversizedAuxiliaryWriteRejected() {
        try {
            PxcProtocol.auxiliary(16, 0, new byte[9000]);
            throw new AssertionError("应拒绝超长配套帧");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("过长"));
        }
    }
}
