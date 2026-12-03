package com.hondadash.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 本田预设、尺寸上限校验、排版与 AVC 级别。 */
public class StreamProfileTest {

    @Test public void hondaPresetIsFullyAdaptive() {
        StreamProfile honda = StreamProfile.honda();
        // 兜底画布只用于首次连接前的预览比例；没有尺寸上限，回包尺寸完全跟随仪表
        assertEquals(480, honda.width());
        assertEquals(640, honda.height());
        assertEquals(0, honda.capWidth());
        assertEquals(0, honda.capHeight());
        assertEquals(30, honda.fps());
        assertEquals(3_000_000, honda.bitrate());
        assertTrue(honda.label().contains("自动尺寸"));
    }

    @Test public void fitLetterboxesAndKeepsAspect() {
        float[] rect = StreamProfile.honda().rect(848, 480);
        // 848×480 横屏放进 480×640 兜底画布：宽度铺满、上下各留一条黑边
        assertEquals(0f, rect[0], 0.01f);
        assertEquals(480f, rect[2], 0.01f);
        assertEquals(271.7f, rect[3] - rect[1], 1f);
        assertEquals((640f - (rect[3] - rect[1])) / 2, rect[1], 1f);
    }

    @Test public void cropFillsAndExtendsPastBounds() {
        StreamProfile crop = new StreamProfile(480, 640, 30, 3_000_000, 0, 0, StreamProfile.Scale.CROP);
        float[] rect = crop.rect(848, 480);
        assertTrue(rect[0] < 0f);
        assertEquals(640f, rect[3] - rect[1], 0.5f);
    }

    @Test public void stretchUsesWholeCanvas() {
        StreamProfile stretch = new StreamProfile(480, 640, 30, 3_000_000, 0, 0, StreamProfile.Scale.STRETCH);
        assertArrayEquals(new float[]{0, 0, 480, 640}, stretch.rect(848, 480), 0.01f);
    }

    @Test public void avcLevelAccountsForFrameRateAndMacroblockPadding() {
        assertEquals(30, StreamProfile.avcLevel(480, 640, 30));
        assertEquals(31, StreamProfile.avcLevel(1024, 480, 25)); // 1920 宏块，超出 Level 3
        assertEquals(31, StreamProfile.avcLevel(1280, 720, 30)); // 未超出 Level 3.1 的每秒宏块上限
        assertEquals(40, StreamProfile.avcLevel(1920, 1080, 30));
    }

    @Test(expected = IllegalArgumentException.class)
    public void oddCanvasRejected() {
        new StreamProfile(481, 624, 30, 3_000_000, 0, 0, StreamProfile.Scale.FIT);
    }

    @Test(expected = IllegalArgumentException.class)
    public void capWithoutItsPairRejected() {
        new StreamProfile(480, 624, 30, 3_000_000, 480, 0, StreamProfile.Scale.FIT);
    }

    @Test(expected = IllegalArgumentException.class)
    public void capLargerThanCanvasRejected() {
        new StreamProfile(480, 480, 30, 3_000_000, 480, 624, StreamProfile.Scale.FIT);
    }

    @Test(expected = IllegalArgumentException.class)
    public void excessivePixelsRejected() {
        new StreamProfile(1920, 1920, 30, 3_000_000, 0, 0, StreamProfile.Scale.FIT);
    }

    @Test(expected = IllegalArgumentException.class)
    public void absurdFpsRejected() {
        new StreamProfile(480, 624, 60, 3_000_000, 0, 0, StreamProfile.Scale.FIT);
    }
}
