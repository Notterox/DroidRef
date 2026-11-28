package com.xiaopo.flying.sticker.ink

import android.graphics.Canvas
import com.xiaopo.flying.sticker.Sticker
import com.xiaopo.flying.sticker.StickerView
import com.xiaopo.flying.sticker.StickerViewModel

/**
 * Draws ink with the board: each image's ink right after the image (so images above cover it),
 * board ink above all images, and the stroke being drawn on top of its layer.
 */
class InkDecorator(private val vm: StickerViewModel) : StickerView.StickerDecorator {
    override fun afterSticker(canvas: Canvas, sticker: Sticker) {
        val show = vm.showInk.value == true
        val live = vm.liveStroke
        val liveHere = live != null && (vm.liveStrokeTarget as? InkTarget.OnSticker)?.sticker === sticker
        if ((!show || sticker.ink.isEmpty()) && !liveHere) return
        val toScreen = sticker.finalMatrix
        if (show) InkRenderer.draw(canvas, sticker.ink, toScreen, sticker.croppedBounds)
        if (liveHere) InkRenderer.draw(canvas, listOf(live!!), toScreen, sticker.croppedBounds)
    }

    override fun afterStickers(canvas: Canvas) {
        val toScreen = vm.layerToScreen(InkTarget.Board)
        if (vm.showInk.value == true) InkRenderer.draw(canvas, vm.boardInk, toScreen)
        val live = vm.liveStroke
        if (live != null && vm.liveStrokeTarget is InkTarget.Board) InkRenderer.draw(canvas, listOf(live), toScreen)
    }
}
