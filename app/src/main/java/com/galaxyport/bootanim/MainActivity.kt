package com.galaxyport.bootanim

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var tvZipName: TextView
    private lateinit var tvZipDetails: TextView
    private lateinit var btnSelect: Button
    private lateinit var btnApply: Button
    private lateinit var btnReset: TextView

    private var selectedZipFile: File? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { handleSelectedFile(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#09090C")
        window.navigationBarColor = Color.parseColor("#09090C")
        setContentView(R.layout.activity_main)

        tvZipName = findViewById(R.id.tvZipName)
        tvZipDetails = findViewById(R.id.tvZipDetails)
        btnSelect = findViewById(R.id.btnSelect)
        btnApply = findViewById(R.id.btnApply)
        btnReset = findViewById(R.id.btnReset)

        btnSelect.setOnClickListener { filePicker.launch("*/*") }
        btnApply.setOnClickListener { applyAnimation() }
        btnReset.setOnClickListener { resetDefaultAnimation() }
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
        btnSelect.isEnabled = false
        btnApply.isEnabled = false

        if (name.endsWith(".mp4") || mime.startsWith("video/")) {
            tvZipName.text = "Converting video..."
            tvZipDetails.text = "Extracting frames (1200x2000 @ 24fps) into 0% STORE bootanimation.zip..."
            Thread { convertMp4ToBootAnim(uri) }.start()
        } else {
            tvZipName.text = "Checking ZIP..."
            tvZipDetails.text = "Validating desc.txt and compression..."
            Thread { parseAndEnsureStoredZip(uri) }.start()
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

    private fun convertMp4ToBootAnim(uri: Uri) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
            val fps = 24
            val stepUs = 1_000_000L / fps
            val maxFrames = 180
            val totalFrames = minOf((durationMs * fps / 1000).toInt().coerceAtLeast(1), maxFrames)

            val outZip = File(cacheDir, "bootanimation.zip")
            ZipOutputStream(FileOutputStream(outZip)).use { zos ->
                val desc = "1200 2000 $fps\nc 1 0 part0\n".toByteArray(Charsets.UTF_8)
                writeStoredEntry(zos, "desc.txt", desc)

                for (i in 0 until totalFrames) {
                    val frame = retriever.getFrameAtTime(i * stepUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val canvasBmp = Bitmap.createBitmap(1200, 2000, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(canvasBmp)
                    canvas.drawColor(Color.BLACK)
                    val scale = minOf(1200f / frame.width, 2000f / frame.height)
                    val w = (frame.width * scale).toInt()
                    val h = (frame.height * scale).toInt()
                    val scaled = Bitmap.createScaledBitmap(frame, w, h, true)
                    canvas.drawBitmap(scaled, (1200f - w) / 2f, (2000f - h) / 2f, null)

                    val bos = ByteArrayOutputStream()
                    canvasBmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
                    writeStoredEntry(zos, String.format("part0/%04d.png", i + 1), bos.toByteArray())

                    frame.recycle()
                    scaled.recycle()
                    canvasBmp.recycle()

                    if (i % 15 == 0) {
                        runOnUiThread { tvZipDetails.text = "Converting frame ${i + 1} / $totalFrames..." }
                    }
                }
            }

            selectedZipFile = outZip
            val sizeMb = outZip.length() / (1024.0 * 1024.0)
            runOnUiThread {
                tvZipName.text = "bootanimation.zip ready"
                tvZipDetails.text = "• Converted from MP4 ($totalFrames frames)\n• Resolution: 1200 x 2000 @ $fps FPS\n• Size: ${String.format("%.2f", sizeMb)} MB\n• Compression: 0% STORE (Valid)"
                btnSelect.isEnabled = true
                btnApply.isEnabled = true
            }
        } catch (e: Exception) {
            runOnUiThread {
                tvZipName.text = "Conversion failed"
                tvZipDetails.text = e.localizedMessage
                btnSelect.isEnabled = true
                btnApply.isEnabled = false
            }
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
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
                            if (!entry.isDirectory) {
                                writeStoredEntry(zos, entry.name, zis.readBytes())
                            }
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
            val sizeMb = destFile.length() / (1024.0 * 1024.0)
            runOnUiThread {
                tvZipName.text = "bootanimation.zip ready"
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

    private fun runRoot(cmd: String): Boolean {
        return try {
            val p = Runtime.getRuntime().exec("su")
            p.outputStream.bufferedWriter().use {
                it.write("$cmd\nexit\n")
                it.flush()
            }
            p.waitFor() == 0
        } catch (_: Exception) { false }
    }

    private fun applyAnimation() {
        val file = selectedZipFile ?: return
        val cachePath = file.absolutePath
        btnApply.isEnabled = false
        btnApply.text = "Applying..."

        Thread {
            val script = """
                mount -o remount,rw /system 2>/dev/null || mount -o remount,rw /
                if [ -f /system/media/bootanimation.zip ] && [ ! -f /system/media/bootanimation_stock.zip ]; then
                    cp /system/media/bootanimation.zip /system/media/bootanimation_stock.zip
                    chmod 644 /system/media/bootanimation_stock.zip
                    chcon u:object_r:system_file:s0 /system/media/bootanimation_stock.zip
                fi
                cp $cachePath /system/media/bootanimation.zip
                chmod 644 /system/media/bootanimation.zip
                chcon u:object_r:system_file:s0 /system/media/bootanimation.zip
                sync
                mount -o remount,ro /system 2>/dev/null || mount -o remount,ro /
            """.trimIndent()

            val success = runRoot(script)
            runOnUiThread {
                btnApply.isEnabled = true
                btnApply.text = "Apply animation"
                Toast.makeText(
                    this,
                    if (success) "Boot animation applied! Reboot to test." else "Failed: Root access was denied.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun resetDefaultAnimation() {
        Thread {
            val script = """
                mount -o remount,rw /system 2>/dev/null || mount -o remount,rw /
                if [ -f /system/media/bootanimation_stock.zip ]; then
                    cp /system/media/bootanimation_stock.zip /system/media/bootanimation.zip
                    chmod 644 /system/media/bootanimation.zip
                    chcon u:object_r:system_file:s0 /system/media/bootanimation.zip
                fi
                sync
                mount -o remount,ro /system 2>/dev/null || mount -o remount,ro /
            """.trimIndent()

            val success = runRoot(script)
            runOnUiThread {
                if (success) {
                    tvZipName.text = "Stock restored"
                    tvZipDetails.text = "Restored stock GalaxyPort bootanimation.zip."
                    btnApply.isEnabled = false
                    Toast.makeText(this, "Stock animation restored!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Failed: Root access was denied.", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
