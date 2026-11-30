package com.maixsnap.python

import android.content.Context
import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.maixsnap.camera.MaixCameraController
import com.maixsnap.comm.MaixAudioBridge
import com.maixsnap.comm.MaixCommServer
import com.maixsnap.comm.MaixJpegStreamer
import com.maixsnap.comm.MaixUartManager
import com.maixsnap.display.MaixDisplayBridge
import com.maixsnap.npu.MaixNnEngine
import com.maixsnap.vision.MaixImageStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages embedded CPython execution (via Chaquopy) of MaixCAM 2 / MaixPy scripts.
 * Captures live stdout/stderr, manages cooperative interruption, and cleans up hardware
 * resources (Camera2, QNN NPU sessions, UART, TCP, MJPEG streams) after each run.
 */
object PythonRunner {
    private const val TAG = "PythonRunner"

    private val initialized = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    @Volatile private var workerThread: Thread? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _currentScriptName = MutableStateFlow("main.py")
    val currentScriptName: StateFlow<String> = _currentScriptName.asStateFlow()

    private val _consoleLogs = MutableStateFlow<List<String>>(emptyList())
    val consoleLogs: StateFlow<List<String>> = _consoleLogs.asStateFlow()

    private val logListeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun init(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
            appendLog("[MaixSnap] Embedded CPython ready (MaixPy v4 / MaixCAM 2 compatible)")
        }
    }

    fun addLogListener(listener: (String) -> Unit) {
        logListeners.add(listener)
    }

    fun removeLogListener(listener: (String) -> Unit) {
        logListeners.remove(listener)
    }

    @JvmStatic
    fun appendLog(line: String) {
        val current = _consoleLogs.value
        val updated = if (current.size >= 400) {
            current.takeLast(350) + line
        } else {
            current + line
        }
        _consoleLogs.value = updated
        for (l in logListeners) {
            try { l(line) } catch (_: Exception) {}
        }
    }

    fun clearLogs() {
        _consoleLogs.value = emptyList()
    }

    fun runScript(code: String, scriptName: String = "main.py") {
        stopScript()
        _currentScriptName.value = scriptName
        MaixDisplayBridge.setExitFlag(false)
        MaixDisplayBridge.resetDisplayStats()
        running.set(true)
        _isRunning.value = true

        val thread = Thread({
            appendLog(">>> Running $scriptName ...")
            try {
                val py = Python.getInstance()
                val runnerMod = py.getModule("maix._runner")
                runnerMod.callAttr("execute_code", code, scriptName)
                appendLog("<<< $scriptName finished.")
            } catch (t: Throwable) {
                Log.e(TAG, "Script error", t)
                appendLog("[ERROR] ${t.message ?: t.javaClass.simpleName}")
            } finally {
                cleanupHardware()
                running.set(false)
                _isRunning.value = false
            }
        }, "MaixPyRunner")
        workerThread = thread
        thread.start()
    }

    fun stopScript() {
        MaixDisplayBridge.setExitFlag(true)
        val t = workerThread
        if (t != null && t.isAlive) {
            appendLog(">>> Stopping ${_currentScriptName.value} ...")
            try {
                t.interrupt()
                t.join(1500)
            } catch (_: InterruptedException) {
            }
        }
        cleanupHardware()
        running.set(false)
        _isRunning.value = false
    }

    private fun cleanupHardware() {
        try { MaixCameraController.close() } catch (_: Exception) {}
        try { MaixNnEngine.unloadAll() } catch (_: Exception) {}
        try { MaixImageStore.releaseAll() } catch (_: Exception) {}
        try { MaixUartManager.close() } catch (_: Exception) {}
        try { MaixCommServer.stopTcp() } catch (_: Exception) {}
        try { MaixJpegStreamer.stopAll() } catch (_: Exception) {}
        try { MaixAudioBridge.stopAll() } catch (_: Exception) {}
    }
}
