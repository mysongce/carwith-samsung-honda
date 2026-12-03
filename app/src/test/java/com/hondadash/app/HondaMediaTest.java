package com.hondadash.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

/**
 * 本田 PXC 媒体协商：**完全自适应** —— 回包尺寸 = 仪表上报尺寸（偶数对齐），
 * 只在超出编码安全框时等比缩小，绝不按机型硬压。
 */
public class HondaMediaTest {

    private static byte[] config(int width, int height, int fps, int encoder, byte extension) {
        // 30 字节：12 字节头 + 17 字节保留 + 第 29 字节的扩展位（与 iOS captureConfiguration 一致）
        ByteBuffer body = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        body.putShort((short) width).putShort((short) height).putInt(fps).putInt(encoder);
        body.put(new byte[17]);
        body.put(extension);
        return body.array();
    }

    @Test public void portraitReportIsAcceptedAsIsEvenIfTallerThanThePreset() {
        // NWF125 上报 480×638：自适应模式下原样采用，不再压成 480×624
        HondaMedia.Negotiated size = HondaMedia.parse(config(480, 638, 0, 2, (byte) 0));
        assertEquals(480, size.width());
        assertEquals(638, size.height());
        assertEquals(30, size.fps()); // 仪表报 0 时按 30 处理
    }

    @Test public void wideDashesKeepTheirNativeCanvas() {
        // 1080×480 横屏仪表：不能被逐轴 min 压成 480×480
        HondaMedia.Negotiated size = HondaMedia.parse(config(1080, 480, 30, 2, (byte) 0));
        assertEquals(1080, size.width());
        assertEquals(480, size.height());
    }

    @Test public void commonDashesAreUntouched() {
        assertEquals(1024, HondaMedia.parse(config(1024, 600, 30, 2, (byte) 0)).width());
        assertEquals(600, HondaMedia.parse(config(1024, 600, 30, 2, (byte) 0)).height());
        assertEquals(800, HondaMedia.parse(config(800, 480, 30, 2, (byte) 0)).width());
    }

    @Test public void oddReportedHeightRoundsUp() {
        HondaMedia.Negotiated size = HondaMedia.parse(config(800, 385, 25, 2, (byte) 0));
        assertEquals(800, size.width());
        assertEquals(386, size.height());
        assertEquals(25, size.fps());
    }

    @Test public void oversizedLandscapeIsScaledProportionally() {
        // 1920×720 等比缩进 1280×720 安全框：比例不变
        HondaMedia.Negotiated size = HondaMedia.parse(config(1920, 720, 30, 2, (byte) 0));
        assertEquals(1280, size.width());
        assertEquals(480, size.height());
    }

    @Test public void oversizedPortraitIsScaledProportionally() {
        // 1080×1920 等比缩进 720×1280 安全框
        HondaMedia.Negotiated size = HondaMedia.parse(config(1080, 1920, 30, 2, (byte) 0));
        assertEquals(720, size.width());
        assertEquals(1280, size.height());
    }

    @Test public void encoderZeroFallsBackToTwoAndExtensionIsEchoed() {
        HondaMedia.Negotiated size = HondaMedia.parse(config(1024, 600, 30, 0, (byte) 7));
        assertEquals(2, size.encoder());
        assertEquals(7, size.extension());
        assertEquals(1024, size.width());
        assertEquals(600, size.height());
    }

    @Test public void shortConfigWithoutFpsOrEncoderStillParses() {
        byte[] body = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort((short) 800).putShort((short) 480).array();
        HondaMedia.Negotiated size = HondaMedia.parse(body);
        assertEquals(800, size.width());
        assertEquals(480, size.height());
        assertEquals(30, size.fps());
        assertEquals(2, size.encoder());
        assertEquals(0, size.extension());
    }

    @Test public void responseCarriesNegotiatedSizeInNineBytes() {
        byte[] response = HondaMedia.response(new HondaMedia.Negotiated(1080, 480, 30, 2, (byte) 5));
        assertArrayEquals(new byte[]{
                2, 0, 0, 0,                   // encoder = 2
                (byte) 0x38, 0x04,            // 1080
                (byte) 0xE0, 0x01,            // 480
                5                             // 扩展位
        }, response);
    }

    @Test(expected = IllegalArgumentException.class)
    public void absurdDimensionsAreRejected() {
        HondaMedia.parse(config(4096, 638, 30, 2, (byte) 0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void truncatedConfigIsRejected() {
        HondaMedia.parse(new byte[]{1, 2});
    }
}
