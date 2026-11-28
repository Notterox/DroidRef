package xyz.ruin.droidref

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.drawable.BitmapDrawable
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
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.xiaopo.flying.sticker.*
import com.xiaopo.flying.sticker.StickerView.OnStickerOperationListener
import com.xiaopo.flying.sticker.iconEvents.DeleteIconEvent
import com.xiaopo.flying.sticker.iconEvents.FlipHorizontallyEvent
import com.xiaopo.flying.sticker.iconEvents.FlipVerticallyEvent
import com.xiaopo.flying.sticker.iconEvents.ZoomIconEvent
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
    private var rotateToastShowed = false;

    override fun onCreate(savedInstanceState: Bundle?) {
        Timber.plant(Timber.DebugTree())
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        binding = DataBindingUtil.setContentView(this, R.layout.activity_main)

        stickerViewModel = ViewModelProvider(this).get(StickerViewModel::class.java)
        stickerViewModel.stickerOperationListener = MyStickerOperationListener(binding)
        binding.viewModel = stickerViewModel
        binding.executePendingBindings()
        binding.lifecycleOwner = this

        setupIcons()
        setupButtons()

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

    private fun addImageFromUrl(url: String) {
        lifecycleScope.launch {
            showProgress(true)
            try {
                val fetched = withContext(Dispatchers.IO) {
                    ImageFetcher { ImageCodec.readSize(it) != null }.fetch(url)
                }
                Timber.i("Downloaded %d bytes from %s", fetched.bytes.size, fetched.url)
                addImage(fetched.bytes)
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

    private fun setupIcons() {
        //currently you can config your own icons and icon event
        //the event you can custom
        val deleteIcon = BitmapStickerIcon(
            ContextCompat.getDrawable(
                this,
                com.xiaopo.flying.sticker.R.drawable.sticker_ic_close_white_18dp
            ),
            BitmapStickerIcon.LEFT_TOP
        )
        deleteIcon.iconEvent = DeleteIconEvent()
        val zoomIcon = BitmapStickerIcon(
            ContextCompat.getDrawable(
                this,
                com.xiaopo.flying.sticker.R.drawable.sticker_ic_scale_white_18dp
            ),
            BitmapStickerIcon.RIGHT_BOTTOM
        )
        zoomIcon.iconEvent = ZoomIconEvent()
        val flipIcon = BitmapStickerIcon(
            ContextCompat.getDrawable(
                this,
                com.xiaopo.flying.sticker.R.drawable.sticker_ic_flip_white_18dp
            ),
            BitmapStickerIcon.RIGHT_TOP
        )
        flipIcon.iconEvent = FlipHorizontallyEvent()
        val flipVerticallyIcon = BitmapStickerIcon(
            ContextCompat.getDrawable(
                this,
                com.xiaopo.flying.sticker.R.drawable.sticker_ic_flip_vert_white_18dp
            ),
            BitmapStickerIcon.LEFT_BOTTOM
        )
        flipVerticallyIcon.iconEvent = FlipVerticallyEvent()
        stickerViewModel.icons.value = arrayListOf(
            deleteIcon,
            zoomIcon,
            flipIcon,
            flipVerticallyIcon
        )
        stickerViewModel.activeIcons.value = stickerViewModel.icons.value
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
            val board = serializer.snapshot(stickerViewModel)

            lifecycleScope.launch {
                showProgress(true)
                try {
                    withContext(Dispatchers.IO) {
                        saveDir.mkdirs()
                        serializer.write(board, file)
                    }
                    stickerViewModel.currentFileName = fileName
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
                stickerViewModel.isLocked.value = true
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
                stickerViewModel.isLocked.value = true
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
        startActivityForResult(Intent.createChooser(intent, "Select Image"), INTENT_PICK_IMAGE)
    }

    /** Adds the image at [uri] (from a share or the picker). Errors are reported, never thrown. */
    private fun doAddSticker(uri: Uri) {
        lifecycleScope.launch {
            showProgress(true)
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri) ?: throw IOException("No data")
                    stream.use { ImageFetcher.readUpTo(it, ImageFetcher.MAX_IMAGE_BYTES) }
                }
                addImage(bytes)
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
     * It's shown at full resolution unless that exceeds [ImageCodec.MAX_SIDE]/[ImageCodec.MAX_PIXELS].
     */
    private suspend fun addImage(bytes: ByteArray) {
        val (bitmap, sha) = withContext(Dispatchers.Default) {
            val size = ImageCodec.readSize(bytes) ?: throw IOException("Not a supported image")
            val shown = ImageCodec.displaySize(size)
            val bitmap = ImageCodec.decode(bytes, shown) ?: throw IOException("Couldn't decode image")
            Timber.i("Adding %dx%d image, shown at %dx%d", size.width, size.height, bitmap.width, bitmap.height)
            bitmap to StickerViewSerializer.sha256(bytes)
        }
        stickerViewModel.addSticker(DrawableSticker(BitmapDrawable(resources, bitmap), bytes, sha))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode == Activity.RESULT_OK) {
            when (requestCode) {
                INTENT_PICK_IMAGE -> data?.data?.let(::doAddSticker)
                INTENT_PICK_SAVED_FILE -> data?.data?.let(::doLoad)
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun setupButtons() {
        binding.buttonOpen.setOnClickListener { load() }

        binding.buttonSave.setOnClickListener { save() }

        binding.buttonSaveAs.setOnClickListener { saveAs() }

        binding.buttonNew.setOnClickListener {
            AlertDialog.Builder(this)
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setTitle("Confirm")
                .setMessage("Are you sure you want to create a new board?")
                .setPositiveButton("Yes") { _, _ -> newBoard() }
                .setNegativeButton("No", null)
                .show()
        }

        binding.buttonCropAll.setOnClickListener {
            AlertDialog.Builder(this)
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setTitle("Confirm")
                .setMessage("Are you sure you want to crop all images? This will permanently modify the images to match their cropped areas, but it can save  space and improve performance.")
                .setPositiveButton("Yes") { _, _ -> cropAll() }
                .setNegativeButton("No", null)
                .show()
        }

        binding.buttonAdd.setOnClickListener {
            addSticker()
        }

        binding.buttonReset.setOnClickListener { stickerViewModel.resetView() }

        binding.buttonDuplicate.setOnClickListener { stickerViewModel.duplicateCurrentSticker() }

        binding.buttonLock.setOnCheckedChangeListener { _, isToggled ->
            stickerViewModel.isLocked.value = isToggled
        }

        binding.buttonCrop.setOnCheckedChangeListener { _, isToggled ->
            stickerViewModel.isCropActive.value = isToggled
        }

        binding.buttonResetZoom.setOnClickListener {
            stickerViewModel.resetCurrentStickerZoom()
        }

        binding.buttonResetCrop.setOnClickListener {
            stickerViewModel.resetCurrentStickerCropping()
        }

        binding.buttonHideShowUI.setOnCheckedChangeListener { _, isToggled ->
            setUIVisibility(isToggled)
        }
        binding.buttonRotate.setOnLongClickListener {
            stickerViewModel.resetCurrentStickerRotation();
            true
        }
    }

    private fun setUIVisibility(isToggled: Boolean) {
        if (isToggled) {
            binding.toolbarTop.visibility = View.GONE;
            binding.toolbarBottom.visibility = View.GONE;
            val top = ContextCompat.getDrawable(this, R.drawable.ic_baseline_visibility_off_24)
            binding.buttonHideShowUI.setCompoundDrawablesWithIntrinsicBounds(null, top, null, null)
        } else {
            binding.toolbarTop.visibility = View.VISIBLE;
            binding.toolbarBottom.visibility = View.VISIBLE;
            val top = ContextCompat.getDrawable(this, R.drawable.ic_baseline_visibility_24)
            binding.buttonHideShowUI.setCompoundDrawablesWithIntrinsicBounds(null, top, null, null)
        }
    }

    override fun onBackPressed() {
        AlertDialog.Builder(this)
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setTitle("Confirm")
            .setMessage("Are you sure you want to quit?")
            .setPositiveButton("Yes") { _, _ -> finish() }
            .setNegativeButton("No", null)
            .show()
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
    }
}