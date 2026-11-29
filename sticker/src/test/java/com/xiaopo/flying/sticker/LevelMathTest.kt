package com.xiaopo.flying.sticker

import org.junit.Assert.assertEquals
import org.junit.Test

class LevelMathTest {
    @Test
    fun levelSizesHalveAndRoundUp() {
        assertEquals(4096, LevelMath.levelWidth(4096, 0))
        assertEquals(2048, LevelMath.levelWidth(4096, 1))
        assertEquals(2, LevelMath.levelWidth(3, 1))
        assertEquals(1, LevelMath.levelWidth(3, 5))
    }

    @Test
    fun previewIsFirstLevelThatFits() {
        assertEquals(0, LevelMath.previewLevel(512, 300))
        assertEquals(1, LevelMath.previewLevel(513, 300))
        assertEquals(3, LevelMath.previewLevel(3600, 2400)) // 450 x 300
        assertEquals(3, LevelMath.previewLevel(2400, 4096)) // 300 x 512
    }

    @Test
    fun levelMatchesScreenDensity() {
        assertEquals(0, LevelMath.levelFor(2f, 5))
        assertEquals(0, LevelMath.levelFor(1f, 5))
        assertEquals(0, LevelMath.levelFor(0.6f, 5))
        assertEquals(1, LevelMath.levelFor(0.5f, 5))
        assertEquals(1, LevelMath.levelFor(0.3f, 5))
        assertEquals(2, LevelMath.levelFor(0.25f, 5))
        assertEquals(5, LevelMath.levelFor(0.001f, 5)) // capped at the preview
        assertEquals(0, LevelMath.levelFor(0f, 5))
        assertEquals(0, LevelMath.levelFor(Float.NaN, 5))
    }
}
