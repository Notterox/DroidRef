package xyz.ruin.droidref

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.view.DragEvent
import android.provider.MediaStore
import android.view.MotionEvent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.xiaopo.flying.sticker.*
import com.xiaopo.flying.sticker.StickerView.OnStickerOperationListener
import com.xiaopo.flying.sticker.ink.InkDecorator
import com.xiaopo.flying.sticker.ink.InkRenderer
import com.xiaopo.flying.sticker.pureref.PurFormatException
import com.xiaopo.flying.sticker.pureref.PureRefBoards
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import xyz.ruin.droidref.databinding.ActivityMainBinding
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.*


class MainActivity : AppCompatActivity() {
    private lateinit var stickerViewModel: StickerViewModel
    private lateinit var binding: ActivityMainBinding
    private lateinit var chrome: BoardChrome

    private val host = object : BoardChrome.Host {
        override fun newBoard() = confirmNewBoard()
        override fun openBoard() = load()
        override fun save() = this@MainActivity.save()
        override fun saveAs() = this@MainActivity.saveAs()
        override fun exportPureRef() = askName("Export PureRef board", PUREREF_EXTENSION) { exportPureRef(it) }
        override fun exportPng() = askName("Export PNG", "png") { exportPng(it) }
        override fun pickImages() = addSticker()
        override fun pasteImages(at: PointF?) = this@MainActivity.pasteImages(at)
        override fun addFromLink() = askForLink()
        override fun takePhoto() = this@MainActivity.takePhoto()
        override fun applyAllCrops() = confirmCropAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Timber.treeCount() == 0) Timber.plant(Timber.DebugTree())
        super.onCreate(savedInstanceState)
        binding = DataBindingUtil.setContentView(this, R.layout.activity_main)

        stickerViewModel = ViewModelProvider(this).get(StickerViewModel::class.java)
        stickerViewModel.stickerOperationListener = MyStickerOperationListener(binding)
        binding.viewModel = stickerViewModel
        binding.executePendingBindings()
        binding.lifecycleOwner = this

        // Handles (scale corners, rotate, crop) come from StickerView's defaults.
        stickerViewModel.icons.value = ArrayList(binding.stickerView.defaultIcons)
        stickerViewModel.activeIcons.value = stickerViewModel.icons.value
        binding.stickerView.setDecorator(InkDecorator(stickerViewModel))

        chrome = BoardChrome(this, binding.root, stickerViewModel, binding.stickerView, host)
        chrome.setup()
        setupDragAndDrop()

        handleIntent(intent)
        intent.type = null // Don't run again if rotated/etc.
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        when {
            intent?.action == Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("image/") == true) {
                    handleSendImage(intent)
                } else if (intent.type == "text/plain") {
                    handleSendLink(intent)
                }
            }
            intent?.action == Intent.ACTION_SEND_MULTIPLE
                    && intent.type?.startsWith("image/") == true -> {
                handleSendMultipleImages(intent)
            }
        }
    }

    private fun handleSendImage(intent: Intent) {
        (intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri)?.let(this@MainActivity::doAddSticker)
    }

    private fun handleSendMultipleImages(intent: Intent) {
        intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)?.let { images ->
            images.forEach {
                (it as? Uri)?.let(this@MainActivity::doAddSticker)
            }
        }
    }

    private fun handleSendLink(intent: Intent) {
        // Apps often share "Some title https://…", so look for a link anywhere in the text.
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = LinkUrls.extractUrls(text).firstOrNull()
        if (url == null) {
            Toast.makeText(this, "No link found in the shared text", Toast.LENGTH_LONG).show()
            return
        }
        addImageFromUrl(url)
    }

    private fun addImageFromUrl(url: String, cascade: Int = 0, at: PointF? = null) {
        lifecycleScope.launch {
            showProgress(true)
            try {
                val fetched = withContext(Dispatchers.IO) {
                    ImageFetcher { ImageCodec.readSize(it) != null }.fetch(url)
                }
                Timber.i("Downloaded %d bytes from %s", fetched.bytes.size, fetched.url)
                addImage(fetched.bytes, cascade, at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Couldn't add image from %s", url)
                Toast.makeText(this@MainActivity, "Couldn't add image: ${describe(e)}", Toast.LENGTH_LONG).show()
            } finally {
                showProgress(false)
            }
        }
    }

    /** A short, user-facing reason for a failed image load. */
    private fun describe(e: Exception): String = when (e) {
        is ImageFetcher.FetchException -> e.message.orEmpty()
        is java.net.UnknownHostException -> "no connection, or the site doesn't exist"
        is java.net.SocketTimeoutException -> "the site took too long to answer"
        is java.io.FileNotFoundException, is SecurityException -> "the file isn't available"
        is IOException -> e.message?.takeIf { it.length < 60 } ?: "read error"
        else -> "unexpected error"
    }

    private var loadsInProgress = 0

    private fun showProgress(loading: Boolean) {
        loadsInProgress = maxOf(0, loadsInProgress + if (loading) 1 else -1)
        binding.progressBarHolder.visibility = if (loadsInProgress > 0) View.VISIBLE else View.GONE
    }

    private fun save() {
        if (stickerViewModel.currentFileName != null) {
            doSave(stickerViewModel.currentFileName!!)
        } else {
            saveAs()
        }
    }

    private fun saveAs() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle("Choose File Name")

        val formatter = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
        val defaultFileName: String =
            formatter.format(Calendar.getInstance().time) + "." + SAVE_FILE_EXTENSION

        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setText(defaultFileName, TextView.BufferType.EDITABLE)
        builder.setView(input)

        builder.setPositiveButton(
            "OK"
        ) { dialog, which -> doSave(input.text.toString()) }
        builder.setNegativeButton(
            "Cancel"
        ) { dialog, which -> dialog.cancel() }
        builder.setNeutralButton("Export .pur") { _, _ -> exportPureRef(input.text.toString()) }

        builder.show()
    }

    private fun getSaveDirectory() =
        File(
            listOf(
                Environment.getExternalStorageDirectory().absolutePath,
                Environment.DIRECTORY_PICTURES,
                resources.getString(R.string.app_name)
            ).joinToString(File.separator)
        )

    private fun doSave(fileName: String) {
        requestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)

        if (hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            val saveDir = getSaveDirectory()
            val file = File(saveDir, fileName)
            val serializer = StickerViewSerializer()
            stickerViewModel.boardName = File(fileName).nameWithoutExtension
            val board = serializer.snapshot(stickerViewModel)

            lifecycleScope.launch {
                showProgress(true)
                try {
                    withContext(Dispatchers.IO) {
                        saveDir.mkdirs()
                        serializer.write(board, file)
                    }
                    stickerViewModel.currentFileName = fileName
                    chrome.markSaved()
                    Toast.makeText(this@MainActivity, "Saved to $file", Toast.LENGTH_SHORT).show()
                } catch (e: IOException) {
                    Timber.e(e, "Error writing %s", file)
                    Toast.makeText(this@MainActivity, "Error writing $file", Toast.LENGTH_LONG).show()
                } finally {
                    showProgress(false)
                }
            }
        }
    }

    private fun load() {
        requestPermission(Manifest.permission.READ_EXTERNAL_STORAGE)

        if (hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
            val intent = Intent()
            intent.type = "*/*"
            intent.action = Intent.ACTION_GET_CONTENT
            startActivityForResult(
                Intent.createChooser(intent, "Open Saved File"),
                INTENT_PICK_SAVED_FILE
            )
        }
    }

    private fun getFileNameOfUri(uri: Uri): String {
        var result: String? = null
        if (uri.scheme.equals("content")) {
            val cursor: Cursor? = contentResolver.query(uri, null, null, null, null)
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    result = cursor.getString(cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME))
                }
            } finally {
                cursor?.close()
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result!!.lastIndexOf('/')
            if (cut != -1) {
                result = result.substring(cut + 1)
            }
        }
        return result
    }

    private fun doLoad(file: Uri) {
        val fileName = getFileNameOfUri(file)
        when (File(fileName).extension.lowercase(Locale.ROOT)) {
            SAVE_FILE_EXTENSION -> Unit
            PUREREF_EXTENSION -> { importPureRef(file, fileName); return }
            else -> {
                Toast.makeText(this, "Open a DroidRef (.$SAVE_FILE_EXTENSION) or PureRef (.$PUREREF_EXTENSION) board", Toast.LENGTH_LONG).show()
                return
            }
        }

        lifecycleScope.launch {
            showProgress(true)
            try {
                val serializer = StickerViewSerializer()
                val loaded = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(file) ?: throw IOException("Can't open $file")
                    serializer.decode(stream.use { serializer.read(it) }, resources)
                }
                serializer.applyBoard(stickerViewModel, loaded)
                stickerViewModel.currentFileName = fileName
                stickerViewModel.isLocked.value = false
                chrome.markSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // IOException for unreadable files; msgpack exceptions for corrupt ones.
                Timber.e(e, "Error reading %s", file)
                Toast.makeText(this@MainActivity, "Error reading $fileName", Toast.LENGTH_LONG).show()
            } finally {
                showProgress(false)
            }
        }
    }

    /** Opens a PureRef board (1.x or 2.x) as a new, unsaved DroidRef board. */
    private fun importPureRef(file: Uri, fileName: String) {
        val viewWidth = binding.stickerView.width
        val viewHeight = binding.stickerView.height
        lifecycleScope.launch {
            showProgress(true)
            try {
                val imported = withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(file)?.use { ImageFetcher.readUpTo(it, MAX_BOARD_BYTES) }
                        ?: throw IOException("Can't open $fileName")
                    PureRefBoards.import(bytes, resources, viewWidth, viewHeight, cacheDir)
                }
                StickerViewSerializer().applyBoard(stickerViewModel, imported.board)
                // Saving writes a DroidRef board, so don't offer to overwrite the .pur.
                stickerViewModel.currentFileName = null
                stickerViewModel.boardName = File(fileName).nameWithoutExtension
                stickerViewModel.isLocked.value = false
                chrome.markSaved()
                Toast.makeText(this@MainActivity, importSummary(imported), Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Error importing %s", fileName)
                val reason = if (e is PurFormatException) e.message else describe(e)
                Toast.makeText(this@MainActivity, "Couldn't open $fileName: $reason", Toast.LENGTH_LONG).show()
            } finally {
                showProgress(false)
            }
        }
    }

    private fun importSummary(imported: PureRefBoards.Import): String {
        val scene = imported.scene
        val shown = imported.board.stickers.size
        val skipped = listOfNotNull(
            scene.skippedNotes.takeIf { it > 0 }?.let { "$it note" + if (it > 1) "s" else "" },
            scene.skippedLinked.takeIf { it > 0 }?.let { "$it linked image" + if (it > 1) "s" else "" },
            (scene.skippedOther + scene.images.size - shown).takeIf { it > 0 }?.let { "$it other item" + if (it > 1) "s" else "" }
        )
        return "Opened PureRef ${scene.formatVersion} board: $shown image" + (if (shown == 1) "" else "s") +
            if (skipped.isEmpty()) "" else " (not supported, left out: ${skipped.joinToString()})"
    }

    /** Saves the board as a PureRef scene in the save folder. */
    private fun exportPureRef(fileName: String) {
        requestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (!hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return

        val saveDir = getSaveDirectory()
        val file = File(saveDir, File(fileName).nameWithoutExtension + "." + PUREREF_EXTENSION)
        val items = PureRefBoards.snapshot(stickerViewModel)
        lifecycleScope.launch {
            showProgress(true)
            try {
                withContext(Dispatchers.IO) {
                    saveDir.mkdirs()
                    file.outputStream().buffered().use { PureRefBoards.write(items, it) }
                }
                Toast.makeText(this@MainActivity, "Exported to $file", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Error exporting %s", file)
                Toast.makeText(this@MainActivity, "Couldn't export: ${describe(e)}", Toast.LENGTH_LONG).show()
            } finally {
                showProgress(false)
            }
        }
    }

    private fun newBoard() {
        stickerViewModel.removeAllStickers()
        stickerViewModel.resetView()
        stickerViewModel.currentFileName = null
        stickerViewModel.boardName = null
        stickerViewModel.onBoardReplaced(emptyList())
        chrome.markSaved()
    }

    private fun hasUnsavedChanges() =
        (stickerViewModel.stickers.value!!.isNotEmpty() || stickerViewModel.hasInk()) && chrome.isEdited()

    private fun confirmNewBoard() {
        if (!hasUnsavedChanges()) {
            newBoard()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Start a new board?")
            .setMessage("This board has unsaved changes.")
            .setPositiveButton("Discard and start new") { _, _ -> newBoard() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmCropAll() {
        AlertDialog.Builder(this)
            .setTitle("Apply all crops?")
            .setMessage("Trims every image to its crop for good. This can't be undone, but saves space and can speed things up.")
            .setPositiveButton("Apply") { _, _ -> cropAll() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cropAll() {
        stickerViewModel.stickers.value!!.forEach {
            (it as? DrawableSticker)?.cropDestructively(resources)
        }
        binding.stickerView.invalidate()
        Toast.makeText(this, "Cropped all images.", Toast.LENGTH_SHORT).show()
    }

    private fun addSticker() {
        val intent = Intent()
        intent.type = "image/*"
        intent.action = Intent.ACTION_GET_CONTENT
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(Intent.createChooser(intent, "Add images"), INTENT_PICK_IMAGE)
    }

    /** Adds the image at [uri] (from a share or the picker). Errors are reported, never thrown. */
    private fun doAddSticker(uri: Uri) = doAddSticker(uri, 0)

    private fun doAddSticker(uri: Uri, cascade: Int, at: PointF? = null) {
        lifecycleScope.launch {
            showProgress(true)
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri) ?: throw IOException("No data")
                    stream.use { ImageFetcher.readUpTo(it, ImageFetcher.MAX_IMAGE_BYTES) }
                }
                addImage(bytes, cascade, at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // e.g. FileNotFoundException/SecurityException for a URI we can't read.
                Timber.w(e, "Couldn't open image %s", uri)
                Toast.makeText(this@MainActivity, "Couldn't open image: ${describe(e)}", Toast.LENGTH_LONG).show()
            } finally {
                showProgress(false)
            }
        }
    }

    /**
     * Adds an image from its encoded bytes, which are kept as-is and saved with the board.
     * It's shown at full resolution unless that exceeds [ImageCodec.MAX_SIDE]/[ImageCodec.MAX_PIXELS],
     * centred on the board, or on [at] (view coordinates) when given.
     */
    private suspend fun addImage(bytes: ByteArray, cascade: Int = 0, at: PointF? = null) {
        val image = withContext(Dispatchers.Default) {
            val size = ImageCodec.readSize(bytes) ?: throw IOException("Not a supported image")
            val shown = ImageCodec.displaySize(size)
            Timber.i("Adding %dx%d image, shown at %dx%d", size.width, size.height, shown.width, shown.height)
            BoardImage.create(bytes, StickerViewSerializer.sha256(bytes), shown) ?: throw IOException("Couldn't decode image")
        }
        val sticker = DrawableSticker(image)
        stickerViewModel.addSticker(sticker)
        if (at != null) {
            val toWorld = Matrix().also { stickerViewModel.canvasMatrix.value!!.getMatrix().invert(it) }
            val target = floatArrayOf(at.x, at.y).also { toWorld.mapPoints(it) }
            val center = sticker.mappedCenterPoint
            sticker.matrix.postTranslate(target[0] - center.x, target[1] - center.y)
            sticker.recalcFinalMatrix()
            binding.stickerView.invalidate()
        }
        if (cascade > 0) {
            // Several images at once: fan them out so they don't hide each other.
            val step = 32 * resources.displayMetrics.density / stickerViewModel.canvasMatrix.value!!.getMatrix().mapRadius(1f)
            sticker.matrix.postTranslate(cascade * step, cascade * step)
            sticker.recalcFinalMatrix()
            binding.stickerView.invalidate()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode == Activity.RESULT_OK) {
            when (requestCode) {
                INTENT_PICK_IMAGE -> {
                    val clip = data?.clipData
                    if (clip != null && clip.itemCount > 0) {
                        for (i in 0 until clip.itemCount) doAddSticker(clip.getItemAt(i).uri, i)
                    } else {
                        data?.data?.let(::doAddSticker)
                    }
                }
                INTENT_TAKE_PHOTO -> cameraFile?.let { doAddSticker(Uri.fromFile(it)) }
                INTENT_PICK_SAVED_FILE -> data?.data?.let(::doLoad)
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::chrome.isInitialized && chrome.dispatchTouch(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun onBackPressed() {
        if (chrome.onBack()) return
        AlertDialog.Builder(this)
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setTitle("Confirm")
            .setMessage("Are you sure you want to quit?")
            .setPositiveButton("Yes") { _, _ -> finish() }
            .setNegativeButton("No", null)
            .show()
    }

    /** Adds every image and image link on the clipboard, centred on [at] (view coordinates) if given. */
    private fun pasteImages(at: PointF? = null) {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        if (clip == null || clip.itemCount == 0) {
            Toast.makeText(this, "The clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        if (addFromClip(clip, at) == 0) Toast.makeText(this, "No images or image links on the clipboard", Toast.LENGTH_SHORT).show()
    }

    /**
     * Drops from other apps (split screen, freeform windows, desktop mode): images and image
     * links land where they're dropped; a DroidRef or PureRef board file opens.
     */
    private fun setupDragAndDrop() {
        val board = binding.stickerView
        val highlight = GradientDrawable().apply {
            setStroke((3 * resources.displayMetrics.density).toInt(), ContextCompat.getColor(this@MainActivity, R.color.accent))
            setColor(ContextCompat.getColor(this@MainActivity, R.color.accent_softer))
        }
        board.setOnDragListener { _, event ->
            when (event.action) {
                // Anything may hold an image (files often come as application/octet-stream);
                // what can't be used is reported on drop.
                DragEvent.ACTION_DRAG_STARTED -> event.clipDescription != null
                DragEvent.ACTION_DRAG_ENTERED -> board.foreground = highlight
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> board.foreground = null
                DragEvent.ACTION_DROP -> {
                    board.foreground = null
                    onDrop(event)
                }
            }
            true
        }
    }

    private fun onDrop(event: DragEvent) {
        val clip = event.clipData ?: return
        // Grants read access to content from other apps until this activity is destroyed.
        requestDragAndDropPermissions(event)
        val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        val boardFile = uris.firstOrNull { uri ->
            val ext = runCatching { File(getFileNameOfUri(uri)).extension.lowercase(Locale.ROOT) }.getOrNull()
            ext == SAVE_FILE_EXTENSION || ext == PUREREF_EXTENSION
        }
        if (boardFile != null) {
            confirmOpen(boardFile)
            return
        }
        if (addFromClip(clip, PointF(event.x, event.y)) == 0) {
            Toast.makeText(this, "Drop images, image links or board files", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens a board file, asking first if that would lose unsaved changes. */
    private fun confirmOpen(file: Uri) {
        if (!hasUnsavedChanges()) {
            doLoad(file)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Open ${getFileNameOfUri(file)}?")
            .setMessage("This board has unsaved changes.")
            .setPositiveButton("Discard and open") { _, _ -> doLoad(file) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Adds the images and image links in [clip], centred on [at] if given; returns how many. */
    private fun addFromClip(clip: ClipData, at: PointF?): Int {
        Timber.i("Adding from %s", clip)
        // Browsers send a dragged image as the file plus its address as text: take the file only.
        val hasFiles = (0 until clip.itemCount).any { clip.getItemAt(it).uri != null }
        var added = 0
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val uri = item.uri
            if (uri != null) {
                doAddSticker(uri, added++, at)
                continue
            }
            if (hasFiles) continue
            val fromHtml = item.htmlText?.let { html ->
                Regex("""<img[^>]+src\s*=\s*["']([^"']+)""", RegexOption.IGNORE_CASE).findAll(html).map { it.groupValues[1] }.toList()
            }.orEmpty()
            val urls = (fromHtml + LinkUrls.extractUrls(item.text?.toString().orEmpty())).filter { it.startsWith("http") }.distinct()
            for (url in urls) addImageFromUrl(url, added++, at)
        }
        return added
    }

    private fun askForLink() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://…"
            val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            clip?.getItemAt(0)?.text?.toString()?.let { LinkUrls.extractUrls(it).firstOrNull() }?.let { setText(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("Add image from link")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val url = LinkUrls.extractUrls(input.text.toString()).firstOrNull()
                if (url == null) Toast.makeText(this, "That isn't a web address", Toast.LENGTH_SHORT).show()
                else addImageFromUrl(url)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private var cameraFile: File? = null

    private fun takePhoto() {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            cameraFile = file
            startActivityForResult(intent, INTENT_TAKE_PHOTO)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No camera app found", Toast.LENGTH_SHORT).show()
        }
    }

    /** Asks for a file name (no extension), defaulting to the board's name. */
    private fun askName(title: String, extension: String, then: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(chrome.boardTitle())
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("Saved to Pictures/DroidRef as .$extension")
            .setView(input)
            .setPositiveButton("Export") { _, _ -> then(input.text.toString().ifBlank { "board" }) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Renders the whole board, with ink, into one PNG (longest side up to 4096 px). */
    private fun exportPng(name: String) {
        requestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (!hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return
        val vm = stickerViewModel
        val stickers = vm.stickers.value!!
        val bounds = StickerFit.bounds(stickers) ?: RectF()
        if (vm.showInk.value == true) vm.boardInk.forEach { if (bounds.isEmpty) bounds.set(it.bounds) else bounds.union(it.bounds) }
        if (bounds.isEmpty) {
            Toast.makeText(this, "The board is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val margin = maxOf(bounds.width(), bounds.height()) * 0.03f
        bounds.inset(-margin, -margin)
        val scale = minOf(4096f / maxOf(bounds.width(), bounds.height()), 4f)
        val bmp = Bitmap.createBitmap(maxOf(1, (bounds.width() * scale).toInt()), maxOf(1, (bounds.height() * scale).toInt()), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(ContextCompat.getColor(this, R.color.board))
        val toImage = Matrix().apply { setTranslate(-bounds.left, -bounds.top); postScale(scale, scale) }
        for (s in stickers) {
            val saved = Matrix(s.canvasMatrix)
            s.setCanvasMatrix(toImage)
            if (s is DrawableSticker) s.drawSharp(canvas) else s.draw(canvas)
            if (vm.showInk.value == true) InkRenderer.draw(canvas, s.ink, s.finalMatrix, s.croppedBounds)
            s.setCanvasMatrix(saved)
        }
        if (vm.showInk.value == true) InkRenderer.draw(canvas, vm.boardInk, toImage)

        val file = File(getSaveDirectory(), File(name).nameWithoutExtension + ".png")
        lifecycleScope.launch {
            showProgress(true)
            try {
                withContext(Dispatchers.IO) {
                    file.parentFile?.mkdirs()
                    file.outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                Toast.makeText(this@MainActivity, "Exported ${bmp.width}×${bmp.height} PNG to $file", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Timber.e(e, "Error exporting %s", file)
                Toast.makeText(this@MainActivity, "Couldn't export: ${describe(e)}", Toast.LENGTH_LONG).show()
            } finally {
                bmp.recycle()
                showProgress(false)
            }
        }
    }

    private fun hasPermission(permission: String) =
        ActivityCompat.checkSelfPermission(
            this,
            permission
        ) == PackageManager.PERMISSION_GRANTED

    private fun requestPermission(permission: String) {
        if (!hasPermission(permission)) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(permission),
                PERM_RQST_CODE
            )
        }
    }

    internal class MyStickerOperationListener(private val binding: ActivityMainBinding) :
        OnStickerOperationListener {
        override fun onStickerAdded(sticker: Sticker, direction: Int) {
            binding.stickerView.layoutSticker(sticker, direction)
            binding.stickerView.invalidate()
        }

        override fun onStickerClicked(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerDeleted(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerDragFinished(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerTouchedDown(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerZoomFinished(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerFlipped(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerDoubleTapped(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onStickerMoved(sticker: Sticker) {
            binding.stickerView.invalidate()
        }

        override fun onInvalidateView() {
            binding.stickerView.invalidate()
        }
    }

    companion object {
        const val PERM_RQST_CODE = 110
        const val SAVE_FILE_EXTENSION: String = "ref"
        const val PUREREF_EXTENSION: String = "pur"
        const val MAX_BOARD_BYTES = 256L * 1024 * 1024

        const val INTENT_PICK_IMAGE = 1
        const val INTENT_PICK_SAVED_FILE = 2
        const val INTENT_TAKE_PHOTO = 3
    }
}