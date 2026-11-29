package xyz.ruin.droidref

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Boards screen: a grid of every board with its thumbnail, name and last change. It sits
 * over the board view (so the board keeps its state underneath) and opens at startup.
 */
class BoardsScreen(
    private val activity: AppCompatActivity,
    private val parent: ViewGroup,
    private val actions: Actions
) {
    interface Actions {
        fun open(id: String)
        fun newBoard()
        fun importBoard()
        fun rename(entry: BoardLibrary.Entry)
        fun duplicate(entry: BoardLibrary.Entry)
        fun delete(entry: BoardLibrary.Entry)
        fun thumbFile(id: String): File
        /** The board open underneath, if any; it's highlighted. */
        fun currentId(): String?
    }

    private val dp = activity.resources.displayMetrics.density
    private val view: View = LayoutInflater.from(activity).inflate(R.layout.screen_boards, parent, false)
    private val grid = view.findViewById<LinearLayout>(R.id.boardsGrid)
    private val empty = view.findViewById<View>(R.id.boardsEmpty)
    private var entries: List<BoardLibrary.Entry> = emptyList()
    private var builtForWidth = 0

    val isShown get() = view.parent != null

    init {
        view.findViewById<View>(R.id.boardsNew).setOnClickListener { actions.newBoard() }
        view.findViewById<View>(R.id.boardsImport).setOnClickListener { actions.importBoard() }
        view.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            // Split screen, rotation: re-flow the grid for the new width.
            if (r - l != builtForWidth) view.post { build() }
        }
    }

    fun show() {
        if (!isShown) parent.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun hide() {
        if (isShown) parent.removeView(view)
    }

    fun setEntries(list: List<BoardLibrary.Entry>) {
        entries = list
        build()
    }

    private fun build() {
        val width = view.width.takeIf { it > 0 } ?: parent.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
        builtForWidth = width
        grid.removeAllViews()
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        if (entries.isEmpty()) return
        val gap = (12 * dp).toInt()
        val inner = width - (24 * dp).toInt()
        val columns = (inner / (220 * dp)).toInt().coerceIn(2, 6)
        val cardWidth = (inner - gap * (columns - 1)) / columns
        entries.chunked(columns).forEach { rowEntries ->
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until columns) {
                val lp = LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (c > 0) marginStart = gap }
                val entry = rowEntries.getOrNull(c)
                row.addView(if (entry != null) card(entry, cardWidth) else View(activity), lp)
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
        }
    }

    private fun card(entry: BoardLibrary.Entry, width: Int): View {
        val pad = (8 * dp).toInt()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_brush_card)
            setPadding(pad, pad, pad / 2, pad / 2)
            isActivated = entry.id == actions.currentId()
            contentDescription = entry.name
            setOnClickListener { actions.open(entry.id) }
            setOnLongClickListener { showMenu(it, entry); true }
        }
        val thumbHeight = ((width - pad * 1.5f) * 3 / 4).toInt()
        val frame = FrameLayout(activity).apply {
            setBackgroundResource(R.drawable.bg_thumb)
            clipToOutline = true
        }
        val placeholder = ImageView(activity).apply {
            setImageResource(R.drawable.ic_board)
            setColorFilter(ContextCompat.getColor(activity, R.color.track_fill))
        }
        frame.addView(placeholder, FrameLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt(), Gravity.CENTER))
        val thumb = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(thumb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        card.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbHeight).apply { marginEnd = pad / 2 })
        loadThumb(entry, thumb, placeholder)

        val info = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((2 * dp).toInt(), (6 * dp).toInt(), 0, (2 * dp).toInt())
        }
        texts.addView(TextView(activity).apply {
            text = entry.name
            setTextAppearance(R.style.MenuTitle)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(activity).apply {
            text = subtitle(entry)
            setTextAppearance(R.style.MenuSubtitle)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        info.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        info.addView(ImageButton(activity).apply {
            setImageResource(R.drawable.ic_more)
            setBackgroundResource(R.drawable.bg_icon_button)
            setColorFilter(ContextCompat.getColor(activity, R.color.icon))
            contentDescription = "More for ${entry.name}"
            setOnClickListener { showMenu(it, entry) }
        }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
        card.addView(info)
        return card
    }

    private fun subtitle(entry: BoardLibrary.Entry): String {
        val images = "${entry.images} image" + if (entry.images == 1) "" else "s"
        val now = System.currentTimeMillis()
        val time = if (now - entry.updated < DateUtils.MINUTE_IN_MILLIS) "just now"
        else DateUtils.getRelativeTimeSpanString(entry.updated, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        return "$images · $time"
    }

    private fun loadThumb(entry: BoardLibrary.Entry, into: ImageView, placeholder: View) {
        val file = actions.thumbFile(entry.id)
        activity.lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { if (file.exists()) BitmapFactory.decodeFile(file.path) else null } ?: return@launch
            into.setImageBitmap(bmp)
            placeholder.visibility = View.GONE
        }
    }

    private fun showMenu(anchor: View, entry: BoardLibrary.Entry) {
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, "Open")
        menu.menu.add(0, 2, 1, "Rename…")
        menu.menu.add(0, 3, 2, "Duplicate")
        menu.menu.add(0, 4, 3, "Delete…")
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> actions.open(entry.id)
                2 -> actions.rename(entry)
                3 -> actions.duplicate(entry)
                4 -> actions.delete(entry)
            }
            true
        }
        menu.show()
    }
}
