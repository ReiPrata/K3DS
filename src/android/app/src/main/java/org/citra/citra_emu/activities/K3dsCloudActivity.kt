package org.citra.citra_emu.activities

import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.work.WorkManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.citra.citra_emu.NativeLibrary
import org.citra.citra_emu.R
import org.citra.citra_emu.utils.K3dsBackup
import org.citra.citra_emu.utils.BuildUtil
import org.json.JSONObject
import kotlin.system.exitProcess

class K3dsCloudActivity : AppCompatActivity() {
    private val exportDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) runBackup(uri, false) }

    private val importDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.k3ds_cloud_restore)
                .setMessage(R.string.k3ds_cloud_restore_confirm)
                .setPositiveButton(R.string.k3ds_cloud_restore) { _, _ -> runBackup(uri, true) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.k3ds_cloud)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding * 2, padding, padding)
        }
        fun addButton(label: Int, click: () -> Unit) {
            panel.addView(Button(this).apply {
                setText(label)
                setOnClickListener { click() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(TextView(this).apply {
            setText(R.string.k3ds_cloud)
            textSize = 26f
        })
        panel.addView(TextView(this).apply {
            setText(R.string.k3ds_cloud_instructions)
            textSize = 16f
        })
        addButton(R.string.k3ds_cloud_export) {
            val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            exportDocument.launch("K3DS-backup-$timestamp.zip")
        }
        addButton(R.string.k3ds_cloud_restore) { importDocument.launch(arrayOf("*/*")) }
        addButton(android.R.string.cancel) { finish() }
        setContentView(ScrollView(this).apply { addView(panel) })
    }

    private fun runBackup(uri: Uri, restore: Boolean) {
        val progress = ProgressBar(this).apply { isIndeterminate = true }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (restore) R.string.k3ds_cloud_restore else R.string.k3ds_cloud_export)
            .setMessage(R.string.k3ds_cloud_working)
            .setView(progress)
            .setCancelable(false)
            .show()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val context = applicationContext
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO + NonCancellable) {
                runCatching {
                    check(!BuildUtil.isGooglePlayBuild) { getString(R.string.k3ds_cloud_no_folder) }
                    check(!NativeLibrary.isRunning()) { getString(R.string.k3ds_cloud_close_game) }
                    val installs = WorkManager.getInstance(context)
                        .getWorkInfosForUniqueWork("installCiaWork").get()
                    check(installs.none { !it.state.isFinished }) { getString(R.string.k3ds_cloud_close_game) }
                    val path = NativeLibrary.getUserDirectory()
                    check(path.isNotBlank()) { getString(R.string.k3ds_cloud_no_folder) }
                    val root = File(path).canonicalFile
                    check(root.isDirectory && root.canWrite()) { getString(R.string.k3ds_cloud_no_folder) }
                    val settings = CloudPreferences(PreferenceManager.getDefaultSharedPreferences(context))
                    if (restore) {
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IOException("Cannot open backup")
                        input.use { K3dsBackup.restoreBackup(root, it, settings).absolutePath }
                    } else {
                        val temporary = File.createTempFile("k3ds-export-", ".zip", root)
                        try {
                            temporary.outputStream().use { K3dsBackup.exportBackup(root, it, settings.snapshot()) }
                            val output = context.contentResolver.openOutputStream(uri, "wt")
                                ?: throw IOException("Cannot open backup destination")
                            output.use { out -> temporary.inputStream().use { it.copyTo(out, 64 * 1024) } }
                            ""
                        } finally {
                            temporary.delete()
                        }
                    }
                }
            }
            dialog.dismiss()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            result.fold(
                onSuccess = { recovery ->
                    val message = if (restore) getString(R.string.k3ds_cloud_restored, recovery)
                        else getString(R.string.k3ds_cloud_exported)
                    MaterialAlertDialogBuilder(this@K3dsCloudActivity)
                        .setTitle(R.string.k3ds_cloud)
                        .setMessage(message)
                        .setCancelable(!restore)
                        .setPositiveButton(if (restore) R.string.k3ds_cloud_exit else android.R.string.ok) { _, _ ->
                            if (restore) {
                                finishAffinity()
                                exitProcess(0)
                            }
                        }.show()
                },
                onFailure = { error ->
                    MaterialAlertDialogBuilder(this@K3dsCloudActivity)
                        .setTitle(R.string.k3ds_cloud)
                        .setMessage(getString(R.string.k3ds_cloud_error, error.message ?: error.javaClass.simpleName))
                        .setCancelable(!restore)
                        .setPositiveButton(if (restore) R.string.k3ds_cloud_exit else android.R.string.ok) { _, _ ->
                            if (restore) {
                                finishAffinity()
                                exitProcess(0)
                            }
                        }
                        .show()
                }
            )
        }
    }

    // Only portable, explicitly known preferences. Never restore Android URI grants or game paths.
    private class CloudPreferences(private val prefs: SharedPreferences) : K3dsBackup.Preferences {
        private val allowed = setOf(
            "MaterialYouTheme", "ThemeMode", "BlackBackgrounds", "ShowHomeApps", "StaticThemeColor",
            "k3ds_auto_boot", "k3ds_console_region"
        )

        override fun snapshot(): ByteArray {
            val json = JSONObject()
            for ((key, value) in prefs.all) {
                if (key in allowed) {
                    when (value) {
                        is Boolean -> json.put(key, value)
                        is Int -> json.put(key, value)
                    }
                }
            }
            return json.toString().toByteArray(Charsets.UTF_8)
        }

        private fun editor(data: ByteArray): SharedPreferences.Editor {
            val json = JSONObject(data.toString(Charsets.UTF_8))
            val edit = prefs.edit()
            allowed.forEach { edit.remove(it) }
            for (key in json.keys()) {
                require(key in allowed) { "Unsupported Android preference" }
                val value = json.get(key)
                when (key) {
                    "ThemeMode" -> {
                        require(value is Int && value in setOf(-1, 1, 2))
                        edit.putInt(key, value)
                    }
                    "StaticThemeColor" -> {
                        require(value is Int && value in 0..8)
                        edit.putInt(key, value)
                    }
                    "k3ds_console_region" -> {
                        require(value is Int && value in -1..255)
                        edit.putInt(key, value)
                    }
                    else -> {
                        require(value is Boolean)
                        edit.putBoolean(key, value)
                    }
                }
            }
            return edit
        }

        override fun validate(data: ByteArray) { editor(data) }
        override fun restore(data: ByteArray) {
            check(editor(data).commit()) { "Cannot save Android preferences" }
        }
    }
}
