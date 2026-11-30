package com.maixsnap

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.maixsnap.python.PythonRunner
import com.maixsnap.ui.MaixSnapScreen
import com.maixsnap.vision.VirtualFs
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

    private val hasCameraPermission = mutableStateOf(false)
    private val modelsRefreshTrigger = mutableStateOf(0)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasCameraPermission.value = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private val importModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importFileIntoModels(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hasCameraPermission.value =
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPermission.value) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }

        val scheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            secondary = Color(0xFF22C55E),
            background = Color(0xFF0B0F17),
            surface = Color(0xFF131A26),
            surfaceVariant = Color(0xFF192233),
            onPrimary = Color(0xFF05101A),
            onBackground = Color(0xFFE2E8F0),
            onSurface = Color(0xFFE2E8F0)
        )

        setContent {
            MaterialTheme(colorScheme = scheme) {
                MaixSnapScreen(
                    hasCameraPermission = hasCameraPermission.value,
                    modelsRefreshKey = modelsRefreshTrigger.value,
                    onRequestPermission = {
                        permissionLauncher.launch(
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                        )
                    },
                    onImportModelFile = {
                        importModelLauncher.launch(arrayOf("*/*"))
                    }
                )
            }
        }
    }

    private fun importFileIntoModels(uri: Uri) {
        try {
            var displayName = "imported_model.onnx"
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    displayName = cursor.getString(idx) ?: displayName
                }
            }
            val dest = File(VirtualFs.modelsDir(), displayName)
            contentResolver.openInputStream(uri)?.use { ins ->
                FileOutputStream(dest).use { fos ->
                    ins.copyTo(fos)
                }
            }
            PythonRunner.appendLog("[MaixSnap] Imported model: /root/models/${dest.name} (${dest.length() / 1024} KB)")
            modelsRefreshTrigger.value++
        } catch (e: Exception) {
            PythonRunner.appendLog("[ERROR] Import failed: ${e.message}")
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            PythonRunner.stopScript()
        }
        super.onDestroy()
    }
}
