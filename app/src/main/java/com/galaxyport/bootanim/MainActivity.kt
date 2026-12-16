package com.galaxyport.bootanim

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var layoutMain: View
    private lateinit var layoutEditor: View
    private lateinit var tvZipName: TextView
    private lateinit var tvZipDetails: TextView
    private lateinit var btnSelect: Button
    private lateinit var btnApply: Button
    private lateinit var btnReset: TextView

    // Editor views
    private lateinit var btnEditorBack: View
    private lateinit var btnEditorInfo: View
    private lateinit var tvFrameCounter: TextView
    private lateinit var ivFramePreview: ImageView
    private lateinit var llThumbnails: LinearLayout
    private lateinit var sbFrame: SeekBar
    private lateinit var btnPrevFrame: Button
    private lateinit var btnNextFrame: Button
    private lateinit var tvRangeSummary: TextView
    private lateinit var btnSetLoopStart: Button
    private lateinit var btnSetLoopEnd: Button
    private lateinit var btnClearEnd: Button
    private lateinit var btnBuildZip: Button

    private var selectedZipFile: File? = null

    // Editor state
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private var editorRetriever: MediaMetadataRetriever? = null
    @Volatile private var editorSessionId: Int = 0
    private var totalFrames: Int = 1
    private var currentFrame: Int = 0
    private var loopStart: Int = 0
    private var loopEnd: Int = 0
    private var videoFps: Int = 24
    private var videoDurationMs: Long = 3000L
    private var isExporting: Boolean = false

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { handleSelectedFile(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#09090C")
        window.navigationBarColor = Color.parseColor("#09090C")
        setContentView(R.layout.activity_main)

        layoutMain = findViewById(R.id.layoutMain)
        layoutEditor = findViewById(R.id.layoutEditor)
        tvZipName = findViewById(R.id.tvZipName)
        tvZipDetails = findViewById(R.id.tvZipDetails)
        btnSelect = findViewById(R.id.btnSelect)
        btnApply = findViewById(R.id.btnApply)
        btnReset = findViewById(R.id.btnReset)

        btnEditorBack = findViewById(R.id.btnEditorBack)
        tvFrameCounter = findViewById(R.id.tvFrameCounter)
        ivFramePreview = findViewById(R.id.ivFramePreview)
        llThumbnails = findViewById(R.id.llThumbnails)
        sbFrame = findViewById(R.id.sbFrame)
        btnPrevFrame = findViewById(R.id.btnPrevFrame)
        btnNextFrame = findViewById(R.id.btnNextFrame)
        tvRangeSummary = findViewById(R.id.tvRangeSummary)
        btnSetLoopStart = findViewById(R.id.btnSetLoopStart)
        btnSetLoopEnd = findViewById(R.id.btnSetLoopEnd)
        btnClearEnd = findViewById(R.id.btnClearEnd)
        btnBuildZip = findViewById(R.id.btnBuildZip)

        btnSelect.setOnClickListener { filePicker.launch("*/*") }
        btnApply.setOnClickListener { applyAnimation() }
        btnReset.setOnClickListener { resetDefaultAnimation() }

        btnEditorBack.setOnClickListener { if (!isExporting) closeEditor() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (layoutEditor.visibility == View.VISIBLE) {
                    if (!isExporting) closeEditor()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

btnEditorInfo = findViewById(R.id.btnEditorInfo)
btnEditorInfo.setOnClickListener {
    MaterialAlertDialogBuilder(this)
        .setTitle("Frame Editor Guide")
        .setMessage(
            "• Set Loop Start:\nMarks the current frame as where the looping section begins. Frames before it play once as the Intro.\n\n" +
            "• Set Loop End:\nMarks where the loop stops. Frames after it play once as the End animation when Android finishes booting.\n\n" +
            "• Loop to End:\nLoops all the way to the final frame (no separate End animation).\n\n" +
            "• -1 / +1 & Filmstrip:\nTap thumbnails or nudge 1 frame at a time for exact cuts."
        )
        .setPositiveButton("Got it", null)
        .show()
}

        sbFrame.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) jumpToFrame(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnPrevFrame.setOnClickListener { jumpToFrame((currentFrame - 1).coerceAtLeast(0)) }
        btnNextFrame.setOnClickListener { jumpToFrame((currentFrame + 1).coerceAtMost(totalFrames - 1)) }

        btnSetLoopStart.setOnClickListener {
            loopStart = currentFrame
            if (loopEnd < loopStart) loopEnd = loopStart
            updateRangeText()
        }

        btnSetLoopEnd.setOnClickListener {
            loopEnd = currentFrame
            if (loopStart > loopEnd) loopStart = loopEnd
            updateRangeText()
        }

        btnClearEnd.setOnClickListener {
            loopEnd = totalFrames - 1
            updateRangeText()
        }

        btnBuildZip.setOnClickListener { exportFromEditor() }
    }

    override fun onDestroy() {
        super.onDestroy()
        editorSessionId++
        releaseEditorRetriever()
        decodeExecutor.shutdownNow()
    }

    private fun releaseEditorRetriever() {
        try { editorRetriever?.release() } catch (_: Exception) {}
        editorRetriever = null
    }

    private fun getFileName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "file"
    }

    private fun handleSelectedFile(uri: Uri) {
        val name = getFileName(uri).lowercase()
        val mime = contentResolver.getType(uri) ?: ""
        if (name.endsWith(".mp4") || mime.startsWith("video/")) {
            openEditor(uri)
        } else {
            btnSelect.isEnabled = false
            btnApply.isEnabled = false
            tvZipName.text = "Checking ZIP..."
            tvZipDetails.text = "Validating desc.txt and compression..."
            Thread { parseAndEnsureStoredZip(uri) }.start()
        }
    }

    private fun openEditor(uri: Uri) {
        val mySession = ++editorSessionId
        layoutMain.visibility = View.GONE
        layoutEditor.visibility = View.VISIBLE
        ivFramePreview.setImageDrawable(null)
        llThumbnails.removeAllViews()
        tvFrameCounter.text = "Loading..."
        tvRangeSummary.text = "Loading frames..."
        btnBuildZip.isEnabled = false

        decodeExecutor.execute {
            if (mySession != editorSessionId) return@execute
            try {
                releaseEditorRetriever()

                // Copy picked video to a fresh local file so ContentResolver never serves a stale FD
                val localVideo = File(cacheDir, "input_video.mp4")
                if (localVideo.exists()) localVideo.delete()
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(localVideo).use { output -> input.copyTo(output) }
                }

                val r = MediaMetadataRetriever()
                r.setDataSource(localVideo.absolutePath)
                if (mySession != editorSessionId) {
                    r.release()
                    return@execute
                }
                editorRetriever = r

                videoDurationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(100L) ?: 3000L
                videoFps = 24
                totalFrames = ((videoDurationMs * videoFps.toLong()) / 1000L).toInt().coerceIn(1, 240)

                currentFrame = 0
                loopStart = 0
                loopEnd = totalFrames - 1

                runOnUiThread {
                    if (mySession != editorSessionId) return@runOnUiThread
                    sbFrame.max = (totalFrames - 1).coerceAtLeast(0)
                    sbFrame.progress = 0
                    updateRangeText()
                    btnBuildZip.isEnabled = true
                }

                // Load frame 0 into big preview right away
                jumpToFrame(0)

                // Fast hardware-scaled filmstrip (~18 thumbnails, loads in < 1s)
                val thumbCount = minOf(18, totalFrames)
                val thumbStep = maxOf(1, totalFrames / thumbCount)
                val density = resources.displayMetrics.density
                val thumbW = (40 * density).toInt()
                val thumbH = (62 * density).toInt()
                val pad = (2 * density).toInt()

                var idx = 0
                while (idx < totalFrames) {
                    if (mySession != editorSessionId || editorRetriever == null) break
                    val frameIdx = idx
                    val timeUs = (frameIdx.toLong() * 1_000_000L) / videoFps.toLong()
                    val thumb = r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 160)
                    if (thumb != null) {
                        runOnUiThread {
                            if (mySession == editorSessionId && layoutEditor.visibility == View.VISIBLE) {
                                val iv = ImageView(this).apply {
                                    layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
                                        setMargins(pad, 0, pad, 0)
                                    }
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                    setImageBitmap(thumb)
                                    setOnClickListener { jumpToFrame(frameIdx) }
                                }
                                llThumbnails.addView(iv)
                            }
                        }
                    }
                    idx += thumbStep
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (mySession == editorSessionId) {
                        Toast.makeText(this, "Failed to open MP4: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                        closeEditor()
                    }
                }
            }
        }
    }

    private fun closeEditor() {
        editorSessionId++
        layoutEditor.visibility = View.GONE
        layoutMain.visibility = View.VISIBLE
        ivFramePreview.setImageDrawable(null)
        llThumbnails.removeAllViews()
        releaseEditorRetriever()
    }

private fun jumpToFrame(frameIdx: Int) {
        val clamped = frameIdx.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
        currentFrame = clamped
        val mySession = editorSessionId

        runOnUiThread {
            if (mySession == editorSessionId && layoutEditor.visibility == View.VISIBLE) {
                sbFrame.progress = clamped
                tvFrameCounter.text = "Frame ${clamped + 1} / $totalFrames"
            }
        }

        decodeExecutor.execute {
            if (mySession != editorSessionId || currentFrame != clamped) return@execute
            val r = editorRetriever ?: return@execute
            val timeUs = (clamped.toLong() * 1_000_000L) / videoFps.toLong()
            val preview = r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 450, 750)
                ?: r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 450, 750)
                ?: return@execute
            runOnUiThread {
                if (mySession == editorSessionId && currentFrame == clamped && layoutEditor.visibility == View.VISIBLE) {
                    ivFramePreview.setImageBitmap(preview)
                }
            }
        }
    }

    private fun updateRangeText() {
        val introText = if (loopStart > 0) "1–$loopStart" else "None"
        val loopText = "${loopStart + 1}–${loopEnd + 1}"
        val endText = if (loopEnd < totalFrames - 1) "${loopEnd + 2}–$totalFrames" else "None"
        tvRangeSummary.text = "Intro: $introText  |  Loop: $loopText  |  End: $endText"
    }

    private fun exportFromEditor() {
        val r = editorRetriever ?: return
        val mySession = editorSessionId
        isExporting = true
        btnBuildZip.isEnabled = false
        btnSetLoopStart.isEnabled = false
        btnSetLoopEnd.isEnabled = false
        btnClearEnd.isEnabled = false
        btnPrevFrame.isEnabled = false
        btnNextFrame.isEnabled = false
        sbFrame.isEnabled = false

        val savedLoopStart = loopStart
        val savedLoopEnd = loopEnd
        val savedTotal = totalFrames
        val fps = videoFps

        decodeExecutor.execute {
            try {
                val outZip = File(cacheDir, "bootanimation.zip")
                val hasIntro = savedLoopStart > 0
                val hasEnd = savedLoopEnd < savedTotal - 1

                val descSb = StringBuilder("600 1000 $fps\n")
                if (!hasIntro && !hasEnd) {
                    descSb.append("p 0 0 part0\n")
                } else if (hasIntro && !hasEnd) {
                    descSb.append("c 1 0 part0\n")
                    descSb.append("p 0 0 part1\n")
                } else if (!hasIntro && hasEnd) {
                    descSb.append("p 0 0 part0\n")
                    descSb.append("c 1 0 part1\n")
                } else {
                    descSb.append("c 1 0 part0\n")
                    descSb.append("p 0 0 part1\n")
                    descSb.append("c 1 0 part2\n")
                }

                ZipOutputStream(FileOutputStream(outZip)).use { zos ->
                    writeStoredEntry(zos, "desc.txt", descSb.toString().toByteArray(Charsets.UTF_8))

                    for (i in 0 until savedTotal) {
                        if (mySession != editorSessionId) return@execute
                        val timeUs = (i.toLong() * 1_000_000L) / fps.toLong()
                        val frame = r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 600, 1000)
                            ?: r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 600, 1000)
                            ?: continue

                        val canvasBmp = Bitmap.createBitmap(600, 1000, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(canvasBmp)
                        canvas.drawColor(Color.BLACK)
                        val scale = minOf(600f / frame.width, 1000f / frame.height)
                        val w = (frame.width * scale).toInt().coerceAtLeast(1)
                        val h = (frame.height * scale).toInt().coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(frame, w, h, true)
                        canvas.drawBitmap(scaled, (600f - w) / 2f, (1000f - h) / 2f, null)

                        val bos = ByteArrayOutputStream()
                        canvasBmp.compress(Bitmap.CompressFormat.PNG, 90, bos)

                        val folder = when {
                            !hasIntro && !hasEnd -> "part0"
                            hasIntro && !hasEnd -> if (i < savedLoopStart) "part0" else "part1"
                            !hasIntro && hasEnd -> if (i <= savedLoopEnd) "part0" else "part1"
                            else -> when {
                                i < savedLoopStart -> "part0"
                                i <= savedLoopEnd -> "part1"
                                else -> "part2"
                            }
                        }
                        writeStoredEntry(zos, String.format("%s/%04d.png", folder, i + 1), bos.toByteArray())

                        frame.recycle()
                        scaled.recycle()
                        canvasBmp.recycle()

                        if (i % 5 == 0 || i == savedTotal - 1) {
                            runOnUiThread { btnBuildZip.text = "Exporting ${i + 1} / $savedTotal..." }
                        }
                    }
                }

                selectedZipFile = outZip
                val savedPath = saveToDownloads(outZip)
                val sizeMb = outZip.length() / (1024.0 * 1024.0)

                runOnUiThread {
                    isExporting = false
                    btnBuildZip.text = "Build & Save bootanimation.zip"
                    btnBuildZip.isEnabled = true
                    btnSetLoopStart.isEnabled = true
                    btnSetLoopEnd.isEnabled = true
                    btnClearEnd.isEnabled = true
                    btnPrevFrame.isEnabled = true
                    btnNextFrame.isEnabled = true
                    sbFrame.isEnabled = true

                    closeEditor()
                    tvZipName.text = "Saved to $savedPath"
                    tvZipDetails.text = "• ${tvRangeSummary.text}\n• Resolution: 600 x 1000 @ $fps FPS\n• Size: ${String.format("%.2f", sizeMb)} MB\n• Compression: 0% STORE (Valid)"
                    btnApply.isEnabled = true
                    Toast.makeText(this, "Saved to $savedPath", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isExporting = false
                    btnBuildZip.text = "Build & Save bootanimation.zip"
                    btnBuildZip.isEnabled = true
                    btnSetLoopStart.isEnabled = true
                    btnSetLoopEnd.isEnabled = true
                    btnClearEnd.isEnabled = true
                    btnPrevFrame.isEnabled = true
                    btnNextFrame.isEnabled = true
                    sbFrame.isEnabled = true
                    Toast.makeText(this, "Export failed: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun writeStoredEntry(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc.value
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun saveToDownloads(srcFile: File): String {
        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        var name = "bootanimation.zip"
        var idx = 1
        while (File(dlDir, name).exists() || downloadExistsInMediaStore(name)) {
            name = "bootanimation_$idx.zip"
            idx++
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert failed")
        contentResolver.openOutputStream(uri)?.use { out ->
            srcFile.inputStream().use { inp -> inp.copyTo(out) }
        }
        return "Downloads/$name"
    }

    private fun downloadExistsInMediaStore(displayName: String): Boolean {
        val proj = arrayOf(MediaStore.Downloads._ID)
        val sel = "${MediaStore.Downloads.DISPLAY_NAME}=?"
        contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, arrayOf(displayName), null)?.use {
            return it.count > 0
        }
        return false
    }

    private fun parseAndEnsureStoredZip(uri: Uri) {
        try {
            val destFile = File(cacheDir, "bootanimation.zip")
            var hasDesc = false
            var needsRepack = false
            var resolutionInfo = "Unknown"

            ZipInputStream(contentResolver.openInputStream(uri)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name == "desc.txt") {
                        hasDesc = true
                        val firstLine = zis.bufferedReader().readLine()
                        if (!firstLine.isNullOrBlank()) {
                            val p = firstLine.trim().split("\\s+".toRegex())
                            if (p.size >= 3) resolutionInfo = "${p[0]} x ${p[1]} @ ${p[2]} FPS"
                        }
                    }
                    if (!entry.isDirectory && entry.method != ZipEntry.STORED) needsRepack = true
                    entry = zis.nextEntry
                }
            }

            if (!hasDesc) {
                runOnUiThread {
                    tvZipName.text = "Invalid Animation"
                    tvZipDetails.text = "Error: desc.txt was not found inside this ZIP."
                    btnSelect.isEnabled = true
                    btnApply.isEnabled = false
                }
                return
            }

            if (needsRepack) {
                ZipInputStream(contentResolver.openInputStream(uri)).use { zis ->
                    ZipOutputStream(FileOutputStream(destFile)).use { zos ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) writeStoredEntry(zos, entry.name, zis.readBytes())
                            entry = zis.nextEntry
                        }
                    }
                }
            } else {
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output -> input.copyTo(output) }
                }
            }

            selectedZipFile = destFile
            val savedPath = saveToDownloads(destFile)
            val sizeMb = destFile.length() / (1024.0 * 1024.0)
            runOnUiThread {
                tvZipName.text = "Saved to $savedPath"
                tvZipDetails.text = "• Resolution: $resolutionInfo\n• Size: ${String.format("%.2f", sizeMb)} MB\n• Compression: 0% STORE (${if (needsRepack) "Auto-fixed" else "Valid"})"
                btnSelect.isEnabled = true
                btnApply.isEnabled = true
            }
        } catch (e: Exception) {
            runOnUiThread {
                tvZipName.text = "Selection failed"
                tvZipDetails.text = e.localizedMessage
                btnSelect.isEnabled = true
                btnApply.isEnabled = false
            }
        }
    }

    private fun applyAnimation() {
        val file = selectedZipFile ?: return
        btnApply.isEnabled = false
        btnApply.text = "Applying..."

        Thread {
            var success = false
            var errMsg = ""
            try {
                val targetDir = File("/data/misc/bootanim")
                if (!targetDir.exists()) targetDir.mkdirs()
                val targetFile = File(targetDir, "bootanimation.zip")
                file.copyTo(targetFile, overwrite = true)
                targetFile.setReadable(true, false)
                success = true
            } catch (e: Exception) {
                errMsg = e.localizedMessage ?: "Write failed"
            }

            runOnUiThread {
                btnApply.isEnabled = true
                btnApply.text = "Apply animation"
                Toast.makeText(
                    this,
                    if (success) "Boot animation applied! Reboot to test." else "Failed: $errMsg",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun resetDefaultAnimation() {
        Thread {
            var success = false
            var errMsg = ""
            try {
                val stockFile = File("/system/media/bootanimation_stock.zip")
                val targetFile = File("/data/misc/bootanim/bootanimation.zip")
                if (stockFile.exists()) {
                    stockFile.copyTo(targetFile, overwrite = true)
                    targetFile.setReadable(true, false)
                    success = true
                } else {
                    errMsg = "Stock backup not found"
                }
            } catch (e: Exception) {
                errMsg = e.localizedMessage ?: "Restore failed"
            }

            runOnUiThread {
                if (success) {
                    tvZipName.text = "Stock restored"
                    tvZipDetails.text = "Restored stock GalaxyPort bootanimation.zip."
                    btnApply.isEnabled = false
                    Toast.makeText(this, "Stock animation restored!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Failed: $errMsg", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
