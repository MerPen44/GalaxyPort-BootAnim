package com.galaxyport.bootanim

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var tvZipName: TextView
    private lateinit var tvZipDetails: TextView
    private lateinit var btnSelect: Button
    private lateinit var btnApply: Button
    private lateinit var btnReset: TextView

    private var selectedZipFile: File? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { parseAndStageZip(it) }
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

        btnSelect.setOnClickListener {
            filePicker.launch("application/zip")
        }

        btnApply.setOnClickListener {
            applyAnimation()
        }

        btnReset.setOnClickListener {
            resetDefaultAnimation()
        }
    }

    private fun parseAndStageZip(uri: Uri) {
        try {
            val destFile = File(cacheDir, "bootanimation.zip")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }

            var hasDesc = false
            var isStore = true
            var resolutionInfo = "Unknown"

            // Parse ZIP headers
            val zis = ZipInputStream(contentResolver.openInputStream(uri))
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (entry.name == "desc.txt") {
                    hasDesc = true
                    val descText = zis.bufferedReader().readLine()
                    if (!descText.isNullOrBlank()) {
                        val parts = descText.trim().split("\\s+".toRegex())
                        if (parts.size >= 3) {
                            resolutionInfo = "${parts[0]} x ${parts[1]} @ ${parts[2]} FPS"
                        }
                    }
                }
                if (entry.method != ZipEntry.STORED) {
                    isStore = false
                }
                entry = zis.nextEntry
            }
            zis.close()

            if (!hasDesc) {
                tvZipName.text = "Invalid Animation"
                tvZipDetails.text = "Error: desc.txt was not found inside this ZIP."
                btnApply.isEnabled = false
                return
            }

            val sizeMb = destFile.length() / (1024.0 * 1024.0)
            selectedZipFile = destFile

            tvZipName.text = "bootanimation.zip ready"
            tvZipDetails.text = "• Resolution: $resolutionInfo\n" +
                    "• Size: ${String.format("%.2f", sizeMb)} MB\n" +
                    "• Compression: ${if (isStore) "0% STORE (Valid)" else "Warning: Deflated (May fail on some binaries)"}"

            btnApply.isEnabled = true

        } catch (e: Exception) {
            tvZipName.text = "Selection failed"
            tvZipDetails.text = e.localizedMessage
            btnApply.isEnabled = false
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
        } catch (_: Exception) {
            false
        }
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
                if (success) {
                    Toast.makeText(this, "Boot animation applied! Reboot to test.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Failed: Root access was denied.", Toast.LENGTH_LONG).show()
                }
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
