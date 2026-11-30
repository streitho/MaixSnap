package com.maixsnap.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maixsnap.comm.MaixUartManager
import com.maixsnap.comm.NetworkUtil
import com.maixsnap.display.MaixDisplayBridge
import com.maixsnap.npu.MaixNnEngine
import com.maixsnap.python.PythonRunner
import com.maixsnap.server.WebIdeServer
import com.maixsnap.vision.VirtualFs
import kotlinx.coroutines.delay
import java.io.File

@Composable
fun MaixSnapScreen(
    hasCameraPermission: Boolean,
    modelsRefreshKey: Int,
    onRequestPermission: () -> Unit,
    onImportModelFile: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val isRunning by PythonRunner.isRunning.collectAsState()
    val currentScript by PythonRunner.currentScriptName.collectAsState()
    val fps by MaixDisplayBridge.displayFps.collectAsState()
    var activeScriptFile by remember { mutableStateOf("01_camera_hud.py") }
    var editorCode by remember {
        mutableStateOf(
            File(VirtualFs.scriptsDir(), "01_camera_hud.py").takeIf { it.exists() }?.readText() ?: ""
        )
    }

    Scaffold(
        containerColor = Color(0xFF0B0F17),
        topBar = {
            TopTelemetryBar(
                isRunning = isRunning,
                scriptName = currentScript,
                fps = fps,
                onToggleRun = {
                    if (isRunning) {
                        PythonRunner.stopScript()
                    } else {
                        val f = File(VirtualFs.scriptsDir(), activeScriptFile)
                        val codeToRun = if (editorCode.isNotBlank()) editorCode else if (f.exists()) f.readText() else ""
                        PythonRunner.runScript(codeToRun, activeScriptFile)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF131A26)) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Videocam, "Vision") },
                    label = { Text("Vision") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Code, "Scripts") },
                    label = { Text("Scripts") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Memory, "Models") },
                    label = { Text("NPU & Models") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Terminal, "Console") },
                    label = { Text("IDE & Logs") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> VisionViewportTab(
                    hasCameraPermission = hasCameraPermission,
                    isRunning = isRunning,
                    activeScriptFile = activeScriptFile,
                    onRequestPermission = onRequestPermission,
                    onRunQuick = { name ->
                        val f = File(VirtualFs.scriptsDir(), name)
                        if (f.exists()) {
                            activeScriptFile = name
                            editorCode = f.readText()
                            PythonRunner.runScript(editorCode, name)
                        }
                    },
                    onStop = { PythonRunner.stopScript() }
                )
                1 -> ScriptsEditorTab(
                    activeFile = activeScriptFile,
                    code = editorCode,
                    isRunning = isRunning,
                    onSelectFile = { name ->
                        activeScriptFile = name
                        val f = File(VirtualFs.scriptsDir(), name)
                        if (f.exists()) editorCode = f.readText()
                    },
                    onCodeChange = { editorCode = it },
                    onSave = {
                        File(VirtualFs.scriptsDir(), activeScriptFile).writeText(editorCode)
                        PythonRunner.appendLog("[MaixSnap] Saved /root/scripts/$activeScriptFile")
                    },
                    onRun = {
                        File(VirtualFs.scriptsDir(), activeScriptFile).writeText(editorCode)
                        PythonRunner.runScript(editorCode, activeScriptFile)
                        selectedTab = 0
                    }
                )
                2 -> ModelsAndNpuTab(
                    refreshKey = modelsRefreshKey,
                    onImportModelFile = onImportModelFile
                )
                3 -> ConsoleAndIdeTab()
            }
        }
    }
}

@Composable
private fun TopTelemetryBar(
    isRunning: Boolean,
    scriptName: String,
    fps: Float,
    onToggleRun: () -> Unit
) {
    val npu = remember(isRunning, fps) { MaixNnEngine.getDeviceNpuInfo() }
    Surface(color = Color(0xFF131A26), shadowElevation = 4.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (isRunning) Color(0xFF22C55E) else Color(0xFF64748B))
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "MaixSnap • ${npu.socModel}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF38BDF8)
                )
                Text(
                    if (isRunning) "$scriptName  |  ${String.format("%.1f", fps)} FPS  |  ${npu.activeBackend}"
                    else "Ready • Web IDE :${WebIdeServer.HTTP_PORT} • QNN HTP",
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8)
                )
            }
            Button(
                onClick = onToggleRun,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) Color(0xFFDC2626) else Color(0xFF16A34A)
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (isRunning) "Stop" else "Run", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun VisionViewportTab(
    hasCameraPermission: Boolean,
    isRunning: Boolean,
    activeScriptFile: String,
    onRequestPermission: () -> Unit,
    onRunQuick: (String) -> Unit,
    onStop: () -> Unit
) {
    val bitmap by MaixDisplayBridge.displayBitmap.collectAsState()
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF05070C))
                .onSizeChanged { boxSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { offset ->
                            val nx = (offset.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val ny = (offset.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            MaixDisplayBridge.updateTouch(nx, ny, true)
                            tryAwaitRelease()
                            MaixDisplayBridge.updateTouch(nx, ny, false)
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            MaixDisplayBridge.updateTouch(
                                (offset.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                (offset.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                                true
                            )
                        },
                        onDrag = { change, _ ->
                            val p = change.position
                            MaixDisplayBridge.updateTouch(
                                (p.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                (p.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                                true
                            )
                        },
                        onDragEnd = { MaixDisplayBridge.updateTouch(0f, 0f, false) },
                        onDragCancel = { MaixDisplayBridge.updateTouch(0f, 0f, false) }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = "MaixCAM Display",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        "MaixCAM 2 Vision Viewport",
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (!hasCameraPermission) "Grant Camera permission to start live computer vision."
                        else "Tap Run below or open the Web IDE at http://${NetworkUtil.getLocalIpAddress()}:${WebIdeServer.HTTP_PORT}",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(16.dp))
                    if (!hasCameraPermission) {
                        Button(onClick = onRequestPermission) {
                            Text("Grant Camera Permission")
                        }
                    } else {
                        Button(onClick = { onRunQuick(activeScriptFile) }) {
                            Icon(Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Start $activeScriptFile")
                        }
                    }
                }
            }
        }

        // Quick-launch MaixCAM 2 demos bar
        Surface(color = Color(0xFF131A26)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val quickApps = listOf(
                    "HUD" to "01_camera_hud.py",
                    "YOLO11" to "02_yolo11_detect.py",
                    "Blobs" to "04_color_blob_tracker.py",
                    "QR" to "05_qr_barcode_scanner.py",
                    "Comm" to "06_robotics_comm_protocol.py"
                )
                for ((label, file) in quickApps) {
                    FilterChip(
                        selected = activeScriptFile == file && isRunning,
                        onClick = { onRunQuick(file) },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ScriptsEditorTab(
    activeFile: String,
    code: String,
    isRunning: Boolean,
    onSelectFile: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onSave: () -> Unit,
    onRun: () -> Unit
) {
    val scripts = remember(activeFile) {
        VirtualFs.scriptsDir().listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Scripts:", color = Color(0xFF94A3B8), fontSize = 12.sp)
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                scripts.take(4).forEach { f ->
                    FilterChip(
                        selected = f.name == activeFile,
                        onClick = { onSelectFile(f.name) },
                        label = { Text(f.name.removeSuffix(".py").take(12), fontSize = 10.sp) }
                    )
                }
            }
            IconButton(onClick = onSave) {
                Icon(Icons.Default.Save, "Save", tint = Color(0xFF38BDF8))
            }
            IconButton(onClick = onRun) {
                Icon(Icons.Default.PlayArrow, "Run", tint = Color(0xFF22C55E))
            }
        }

        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            label = { Text("/root/scripts/$activeFile (MaixPy v4)") },
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = Color(0xFFE2E8F0)
            ),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
    }
}

@Composable
private fun ModelsAndNpuTab(
    refreshKey: Int,
    onImportModelFile: () -> Unit
) {
    var selectedBackend by remember { mutableStateOf(MaixNnEngine.preferredBackend) }
    var localRefresh by remember { mutableIntStateOf(0) }
    val npu = remember(refreshKey, localRefresh, selectedBackend) { MaixNnEngine.getDeviceNpuInfo() }
    val files = remember(refreshKey, localRefresh) {
        VirtualFs.modelsDir().listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF131A26))) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Snapdragon NPU & QNN Runtime", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Text("SoC: ${npu.socModel} (${npu.socManufacturer})", fontSize = 12.sp)
                Text(
                    "QNN Hexagon EP: ${if (npu.qnnAvailable) "AVAILABLE (HTP Burst)" else "Fallback Mode"}",
                    fontSize = 12.sp,
                    color = if (npu.qnnAvailable) Color(0xFF22C55E) else Color(0xFFF59E0B)
                )
                Text(
                    "Active Backend: ${npu.activeBackend}  |  Last: ${String.format("%.1f", npu.lastInferenceMs)} ms  |  Runs: ${npu.totalInferences}",
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8)
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("qnn_htp" to "QNN HTP", "qnn_gpu" to "QNN GPU", "nnapi" to "NNAPI", "cpu" to "CPU").forEach { (id, lbl) ->
                        FilterChip(
                            selected = selectedBackend == id,
                            onClick = {
                                selectedBackend = id
                                MaixNnEngine.preferredBackend = id
                            },
                            label = { Text(lbl, fontSize = 11.sp) }
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("/root/models (${files.size} files)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Button(onClick = onImportModelFile) {
                Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import .onnx / .mud", fontSize = 12.sp)
            }
        }

        Text(
            "Tip: Upload .onnx + .mud files via Web IDE, Import button, or tools/mud_converter.py. " +
                "MaixCAM 2 .mud files referencing .axmodel automatically resolve to matching .onnx weights.",
            fontSize = 11.sp,
            color = Color(0xFF94A3B8)
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(files, key = { it.name }) { f ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF131A26))
                        .border(1.dp, Color(0xFF253249), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(f.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Color(0xFFE2E8F0))
                        val sizeStr = if (f.length() > 1024 * 1024) {
                            String.format("%.2f MB", f.length() / (1024f * 1024f))
                        } else {
                            "${f.length() / 1024} KB"
                        }
                        Text(
                            if (f.extension == "mud") "MaixCAM 2 MUD Manifest • $sizeStr" else "ONNX Model Weights • $sizeStr",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    IconButton(onClick = {
                        f.delete()
                        localRefresh++
                    }) {
                        Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsoleAndIdeTab() {
    val logs by PythonRunner.consoleLogs.collectAsState()
    val listState = rememberLazyListState()
    var ip by remember { mutableStateOf(NetworkUtil.getLocalIpAddress()) }
    var uarts by remember { mutableStateOf(MaixUartManager.listDevices().toList()) }

    LaunchedEffect(Unit) {
        while (true) {
            ip = NetworkUtil.getLocalIpAddress()
            uarts = MaixUartManager.listDevices().toList()
            delay(3000)
        }
    }

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            listState.animateScrollToItem(logs.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF131A26))) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("MaixVision-Style Web IDE & Remote CLI", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Text(
                    "Wi-Fi URL:  http://$ip:${WebIdeServer.HTTP_PORT}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Color(0xFF22C55E)
                )
                Text(
                    "USB ADB:    adb forward tcp:8080 tcp:8080 && adb forward tcp:8081 tcp:8081",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = Color(0xFF94A3B8)
                )
                Text(
                    "MJPEG Feed: http://$ip:${WebIdeServer.HTTP_PORT}/stream  |  Comm TCP:5555",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    color = Color(0xFF94A3B8)
                )
                Text(
                    "USB-OTG UART: ${if (uarts.isEmpty()) "No adapter attached" else uarts.joinToString()}",
                    fontSize = 11.sp,
                    color = if (uarts.isEmpty()) Color(0xFF94A3B8) else Color(0xFF22C55E)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Python Device Console (${logs.size} lines)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            OutlinedButton(onClick = { PythonRunner.clearLogs() }) {
                Text("Clear", fontSize = 11.sp)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF070A10))
                .border(1.dp, Color(0xFF253249), RoundedCornerShape(8.dp))
                .padding(8.dp)
        ) {
            items(logs) { line ->
                val color = when {
                    line.startsWith("[ERROR]") || line.startsWith("[stderr]") || line.contains("Traceback") -> Color(0xFFF87171)
                    line.startsWith(">>>") || line.startsWith("<<<") || line.startsWith("[MaixSnap]") -> Color(0xFF38BDF8)
                    else -> Color(0xFFCBD5E1)
                }
                Text(
                    text = line,
                    color = color,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
    }
}
