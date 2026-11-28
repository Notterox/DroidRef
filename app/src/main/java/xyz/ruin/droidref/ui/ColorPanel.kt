package xyz.ruin.droidref.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.palette.graphics.Palette
import com.xiaopo.flying.sticker.DrawableSticker
import com.xiaopo.flying.sticker.StickerViewModel
import com.xiaopo.flying.sticker.StickerViewSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.ruin.droidref.R
import kotlin.math.abs
import kotlin.math.min

/**
 * The colour panel: Disc / Sliders / Palettes, colours picked out of the board's images, and
 * recently used colours. Reports picks through [onColor].
 */
class ColorPanel(
    private val activity: AppCompatActivity,
    private val panel: View,
    private val vm: StickerViewModel,
    private val onColor: (Int) -> Unit
) {
    private val dp = activity.resources.displayMetrics.density
    private val disc = panel.findViewById<ColorDiscView>(R.id.colorDisc)
    private val sliders = panel.findViewById<LinearLayout>(R.id.colorSliders)
    private val palettes = panel.findViewById<LinearLayout>(R.id.colorPalettes)
    private val boardRow = panel.findViewById<LinearLayout>(R.id.boardSwatches)
    private val boardNote = panel.findViewById<TextView>(R.id.boardSwatchesNote)
    private val recentRow = panel.findViewById<LinearLayout>(R.id.recentSwatches)
    private val newView = panel.findViewById<View>(R.id.colorNew)
    private val previousView = panel.findViewById<View>(R.id.colorPrevious)

    private val recent = ArrayList<Int>()
    private var previous = Color.BLACK
    private var page = R.id.segDisc
    private val hsvSliders = ArrayList<BarSlider>()
    private var boardColors: List<Int> = emptyList()
    private var boardSampledFrom = -1

    init {
        disc.onColorChange = { c, done -> pick(c, done) }
        for (id in listOf(R.id.segDisc, R.id.segSliders, R.id.segPalettes)) {
            panel.findViewById<View>(id).setOnClickListener { showPage(id) }
        }
        panel.findViewById<View>(R.id.colorResample).setOnClickListener { sampleBoard(force = true) }
        buildSliders()
        buildPalettes()
        showPage(page)
    }

    fun onOpen() {
        previous = vm.inkColor.value!!
        disc.color = previous
        syncSliders()
        refreshPreview()
        refreshRecent()
        if (boardSampledFrom != vm.stickers.value!!.size) sampleBoard(force = false)
    }

    fun onClose() {
        addRecent(vm.inkColor.value!!)
    }

    private fun pick(color: Int, done: Boolean) {
        onColor(color)
        if (page != R.id.segDisc) disc.color = color
        if (page != R.id.segSliders) syncSliders()
        refreshPreview()
        if (done) addRecent(color)
    }

    fun addRecent(color: Int) {
        recent.remove(color)
        recent.add(0, color)
        while (recent.size > 8) recent.removeAt(recent.size - 1)
        refreshRecent()
    }

    private fun showPage(id: Int) {
        page = id
        for (seg in listOf(R.id.segDisc, R.id.segSliders, R.id.segPalettes)) panel.findViewById<View>(seg).isActivated = seg == id
        disc.visibility = if (id == R.id.segDisc) View.VISIBLE else View.GONE
        sliders.visibility = if (id == R.id.segSliders) View.VISIBLE else View.GONE
        palettes.visibility = if (id == R.id.segPalettes) View.VISIBLE else View.GONE
        syncSliders()
    }

    private fun refreshPreview() {
        newView.background = roundedLeft(vm.inkColor.value!!, true)
        previousView.background = roundedLeft(previous, false)
        previousView.setOnClickListener { pick(previous, true); disc.color = previous }
    }

    private fun roundedLeft(color: Int, left: Boolean) = GradientDrawable().apply {
        setColor(color)
        val r = 7 * dp
        cornerRadii = if (left) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
    }

    // ---- Sliders: hue, saturation, brightness ----------------------------------------------

    private fun buildSliders() {
        for (label in listOf("Hue", "Saturation", "Brightness")) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(activity).apply {
                text = label
                setTextAppearance(R.style.PanelLabel)
            }, LinearLayout.LayoutParams((84 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            val slider = BarSlider(activity, null).apply {
                setAccentFill(true)
                onChange = { _, done -> pickFromSliders(done) }
            }
            hsvSliders += slider
            row.addView(slider, LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
            sliders.addView(row)
        }
    }

    private fun pickFromSliders(done: Boolean) {
        val c = Color.HSVToColor(floatArrayOf(hsvSliders[0].value * 359.9f, hsvSliders[1].value, hsvSliders[2].value))
        pick(c, done)
    }

    private fun syncSliders() {
        if (hsvSliders.isEmpty()) return
        val hsv = FloatArray(3)
        Color.colorToHSV(vm.inkColor.value ?: Color.BLACK, hsv)
        hsvSliders[0].value = hsv[0] / 359.9f
        hsvSliders[1].value = hsv[1]
        hsvSliders[2].value = hsv[2]
    }

    // ---- Palettes --------------------------------------------------------------------------

    private fun buildPalettes() {
        for ((name, colors) in presetPalettes) {
            palettes.addView(TextView(activity).apply {
                text = name
                setTextAppearance(R.style.PanelLabel)
                setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
            })
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            fillSwatches(row, colors.map { it.toInt() })
            palettes.addView(row)
        }
    }

    // ---- From this board -------------------------------------------------------------------

    private fun sampleBoard(force: Boolean) {
        val stickers = vm.stickers.value!!.filterIsInstance<DrawableSticker>()
        if (stickers.isEmpty()) {
            boardColors = emptyList()
            boardSampledFrom = 0
            fillSwatches(boardRow, emptyList())
            boardNote.text = "Add images to pick colours out of them"
            return
        }
        if (!force && boardSampledFrom == stickers.size) return
        val bitmaps = stickers.map { StickerViewSerializer.drawableToBitmap(it.drawable) }.distinct()
        boardNote.text = "Picking colours…"
        activity.lifecycleScope.launch {
            val colors = withContext(Dispatchers.Default) { dominantColors(bitmaps, 8) }
            boardColors = colors
            boardSampledFrom = stickers.size
            fillSwatches(boardRow, colors)
            boardNote.text = "Picked out from the ${stickers.size} image" + (if (stickers.size == 1) "" else "s") + " here"
        }
    }

    /** The [count] most common, clearly different colours across [bitmaps]. */
    private fun dominantColors(bitmaps: List<Bitmap>, count: Int): List<Int> {
        val weighted = HashMap<Int, Int>()
        for (b in bitmaps) {
            val scale = min(1f, 160f / maxOf(b.width, b.height))
            val small = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * scale).toInt()), maxOf(1, (b.height * scale).toInt()), true)
            val palette = Palette.from(small).maximumColorCount(16).clearFilters().generate()
            for (s in palette.swatches) weighted[s.rgb] = (weighted[s.rgb] ?: 0) + s.population
            if (small !== b) small.recycle()
        }
        val result = ArrayList<Int>()
        for ((c, _) in weighted.entries.sortedByDescending { it.value }) {
            if (result.none { distance(it, c) < 40 }) result += c
            if (result.size == count) break
        }
        return result
    }

    private fun distance(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    // ---- Swatches --------------------------------------------------------------------------

    private fun refreshRecent() = fillSwatches(recentRow, recent)

    private fun fillSwatches(row: LinearLayout, colors: List<Int>) {
        row.removeAllViews()
        val current = vm.inkColor.value
        for (c in colors) {
            val sw = SwatchView(activity).apply {
                color = c
                showRing = c == current
                dotSize = 28 * dp
                contentDescription = String.format("Colour #%06X", 0xFFFFFF and c)
                setOnClickListener {
                    pick(c, true)
                    disc.color = c
                }
            }
            row.addView(sw, LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
        }
        // Keep swatches the same size when a row has fewer than 8.
        repeat(maxOf(0, 8 - colors.size)) { row.addView(View(activity), LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f)) }
        if (colors.isEmpty() && row === recentRow) {
            row.removeAllViews()
            row.addView(TextView(activity).apply {
                text = "Colours you use show up here"
                setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
                textSize = 12f
            })
        }
    }

    companion object {
        private val presetPalettes = listOf(
            "Basics" to listOf(0xFF000000, 0xFF5A5A60, 0xFFB8B8BD, 0xFFFFFFFF, 0xFFC0392B, 0xFFE67E22, 0xFFF1C40F, 0xFF27AE60),
            "Cool" to listOf(0xFF1ABC9C, 0xFF16A085, 0xFF3498DB, 0xFF2980B9, 0xFF4FC3F7, 0xFF8E44AD, 0xFF2C3E50, 0xFF34495E),
            "Skin" to listOf(0xFFFFE0BD, 0xFFFFCD94, 0xFFEAC086, 0xFFFFAD60, 0xFFC68642, 0xFF8D5524, 0xFF6B4423, 0xFF3B2219),
            "Markup" to listOf(0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00, 0xFF4CD964, 0xFF5AC8FA, 0xFF007AFF, 0xFFFF2D55, 0xFFFFFFFF)
        )
    }
}
