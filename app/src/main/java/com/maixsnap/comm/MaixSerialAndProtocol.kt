package com.maixsnap.comm

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.maixsnap.display.MaixDisplayBridge
import com.maixsnap.vision.MaixImageStore
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * USB-OTG Serial UART bridge (`maix.uart.UART`) supporting CP210x, CH340, FTDI, PL2303, CDC-ACM
 * so Snapdragon phones can drive Arduino, STM32, ESP32, or Pixhawk robotics controllers directly.
 */
object MaixUartManager {
    private const val TAG = "MaixUartManager"
    const val ACTION_USB_PERMISSION = "com.maixsnap.USB_PERMISSION"

    @Volatile
    private lateinit var appContext: Context
    private var activePort: UsbSerialPort? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @JvmStatic
    fun listDevices(): Array<String> {
        if (!::appContext.isInitialized) return emptyArray()
        val usbMgr = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbMgr)
        return drivers.mapIndexed { idx, d ->
            "/dev/ttyUSB$idx (${d.device.productName ?: "USB-Serial"} VID:${d.device.vendorId} PID:${d.device.productId})"
        }.toTypedArray()
    }

    @JvmStatic
    fun open(baudrate: Int = 115200, dataBits: Int = 8, stopBits: Int = 1, parity: Int = 0): Boolean {
        if (!::appContext.isInitialized) return false
        close()
        val usbMgr = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbMgr)
        if (drivers.isEmpty()) {
            throw IllegalStateException("No USB-OTG serial adapter connected. Connect a CP210x/CH340/FTDI/CDC-ACM adapter via USB-C OTG.")
        }
        val driver = drivers.first()
        if (!usbMgr.hasPermission(driver.device)) {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(appContext, 0, Intent(ACTION_USB_PERMISSION), flags)
            usbMgr.requestPermission(driver.device, pi)
            throw SecurityException("USB Serial permission requested — accept the prompt on screen and re-run.")
        }
        val conn = usbMgr.openDevice(driver.device)
            ?: throw IllegalStateException("Unable to open USB serial device")
        val port = driver.ports.first()
        port.open(conn)
        val sb = when (stopBits) {
            2 -> UsbSerialPort.STOPBITS_2
            else -> UsbSerialPort.STOPBITS_1
        }
        val par = when (parity) {
            1 -> UsbSerialPort.PARITY_ODD
            2 -> UsbSerialPort.PARITY_EVEN
            else -> UsbSerialPort.PARITY_NONE
        }
        port.setParameters(baudrate, dataBits.coerceIn(5, 8), sb, par)
        activePort = port
        Log.i(TAG, "Opened USB-OTG UART @ $baudrate bps")
        return true
    }

    @JvmStatic
    fun write(data: ByteArray): Int {
        val port = activePort ?: return 0
        port.write(data, 500)
        return data.size
    }

    @JvmStatic
    fun read(maxLen: Int = 256, timeoutMs: Int = 100): ByteArray {
        val port = activePort ?: return ByteArray(0)
        val buf = ByteArray(maxLen.coerceIn(1, 4096))
        val n = try {
            port.read(buf, timeoutMs.coerceIn(10, 5000))
        } catch (_: Exception) {
            0
        }
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    @JvmStatic
    fun isOpened(): Boolean = activePort?.isOpen == true

    @JvmStatic
    fun close() {
        try { activePort?.close() } catch (_: Exception) {}
        activePort = null
    }
}

/**
 * Exact Sipeed Maix Application Communication Protocol (`maix.comm.CommProtocol`)
 * Binary frame: [0xAA 0xCA 0xAC 0xBB] [len:u32LE] [flags:u8] [cmd:u8] [body...] [crc16_ibm:u16LE]
 * Supports TCP Server (default port 5555) and USB-OTG UART transport.
 */
object MaixCommServer {
    private const val TAG = "MaixCommServer"
    val HEADER = byteArrayOf(0xAA.toByte(), 0xCA.toByte(), 0xAC.toByte(), 0xBB.toByte())

    private var serverSocket: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Socket>()
    private val running = AtomicBoolean(false)
    private val rxQueue = java.util.concurrent.LinkedBlockingQueue<ByteArray>(256)

    @JvmStatic
    fun crc16Ibm(data: ByteArray, offset: Int = 0, length: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            for (bit in 0 until 8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else (crc ushr 1)
            }
        }
        return crc and 0xFFFF
    }

    @JvmStatic
    fun encodeFrame(cmd: Int, body: ByteArray, flags: Int = 0): ByteArray {
        val payloadLen = 2 + body.size + 2 // flags + cmd + body + crc16
        val baos = ByteArrayOutputStream(8 + payloadLen)
        baos.write(HEADER)
        baos.write(payloadLen and 0xFF)
        baos.write((payloadLen shr 8) and 0xFF)
        baos.write((payloadLen shr 16) and 0xFF)
        baos.write((payloadLen shr 24) and 0xFF)
        baos.write(flags and 0xFF)
        baos.write(cmd and 0xFF)
        baos.write(body)
        val withoutCrc = baos.toByteArray()
        val crc = crc16Ibm(withoutCrc, 0, withoutCrc.size)
        baos.write(crc and 0xFF)
        baos.write((crc shr 8) and 0xFF)
        return baos.toByteArray()
    }

    @JvmStatic
    fun startTcp(port: Int = 5555): Boolean {
        stopTcp()
        return try {
            val ss = ServerSocket(port)
            serverSocket = ss
            running.set(true)
            Thread({
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        clients.add(client)
                        Thread({
                            try {
                                val buf = ByteArray(1024)
                                val ins = client.getInputStream()
                                while (running.get() && !client.isClosed) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    rxQueue.offer(buf.copyOf(n))
                                }
                            } catch (_: Exception) {
                            } finally {
                                clients.remove(client)
                                try { client.close() } catch (_: Exception) {}
                            }
                        }, "MaixCommClient").start()
                    } catch (_: Exception) {
                        break
                    }
                }
            }, "MaixCommTcpServer").start()
            Log.i(TAG, "Maix CommProtocol TCP server started on port $port")
            true
        } catch (e: Exception) {
            Log.e(TAG, "startTcp($port) failed: ${e.message}")
            false
        }
    }

    @JvmStatic
    fun sendTcp(frame: ByteArray): Int {
        var sent = 0
        for (c in clients) {
            try {
                c.getOutputStream().write(frame)
                c.getOutputStream().flush()
                sent++
            } catch (_: Exception) {
                clients.remove(c)
                try { c.close() } catch (_: Exception) {}
            }
        }
        return sent
    }

    @JvmStatic
    fun pollTcp(timeoutMs: Int = 50): ByteArray {
        return rxQueue.poll(timeoutMs.toLong().coerceIn(1, 2000), java.util.concurrent.TimeUnit.MILLISECONDS)
            ?: ByteArray(0)
    }

    @JvmStatic
    fun stopTcp() {
        running.set(false)
        for (c in clients) {
            try { c.close() } catch (_: Exception) {}
        }
        clients.clear()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        rxQueue.clear()
    }
}

/**
 * Built-in HTTP MJPEG Streamer matching `maix.http.JpegStreamer(host, port)` (default port 8000).
 */
object MaixJpegStreamer {
    private val nextId = AtomicInteger(1)
    private val servers = java.util.concurrent.ConcurrentHashMap<Int, StreamerInstance>()

    private class StreamerInstance(val port: Int) {
        val running = AtomicBoolean(true)
        var serverSocket: ServerSocket? = null
        val clientStreams = CopyOnWriteArrayList<OutputStream>()

        fun start() {
            val ss = ServerSocket(port)
            serverSocket = ss
            Thread({
                while (running.get()) {
                    try {
                        val sock = ss.accept()
                        Thread({
                            try {
                                val reader = sock.getInputStream().bufferedReader()
                                val reqLine = reader.readLine() ?: ""
                                while (true) {
                                    val h = reader.readLine() ?: break
                                    if (h.isEmpty()) break
                                }
                                val out = sock.getOutputStream()
                                if (reqLine.contains("/stream")) {
                                    val hdr = (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Cache-Control: no-cache\r\n" +
                                            "Content-Type: multipart/x-mixed-replace; boundary=maixframe\r\n\r\n"
                                        ).toByteArray()
                                    out.write(hdr)
                                    out.flush()
                                    clientStreams.add(out)
                                } else {
                                    val html = "<html><body style='margin:0;background:#000;text-align:center'>" +
                                        "<img src='/stream' style='max-width:100%;max-height:100vh'/></body></html>"
                                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.length}\r\n\r\n$html"
                                    out.write(resp.toByteArray())
                                    out.flush()
                                    sock.close()
                                }
                            } catch (_: Exception) {
                                try { sock.close() } catch (_: Exception) {}
                            }
                        }, "JpegStreamClient").start()
                    } catch (_: Exception) {
                        break
                    }
                }
            }, "JpegStreamer-$port").start()
        }

        fun pushJpeg(jpeg: ByteArray) {
            if (clientStreams.isEmpty() || jpeg.isEmpty()) return
            val header = "--maixframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray()
            val footer = "\r\n".toByteArray()
            for (os in clientStreams) {
                try {
                    os.write(header)
                    os.write(jpeg)
                    os.write(footer)
                    os.flush()
                } catch (_: Exception) {
                    clientStreams.remove(os)
                    try { os.close() } catch (_: Exception) {}
                }
            }
        }

        fun stop() {
            running.set(false)
            for (os in clientStreams) {
                try { os.close() } catch (_: Exception) {}
            }
            clientStreams.clear()
            try { serverSocket?.close() } catch (_: Exception) {}
        }
    }

    @JvmStatic
    fun start(port: Int = 8000): Int {
        val id = nextId.getAndIncrement()
        val inst = StreamerInstance(port)
        inst.start()
        servers[id] = inst
        return id
    }

    @JvmStatic
    fun writeImage(id: Int, imgHandle: Int, quality: Int = 80) {
        val inst = servers[id] ?: return
        val jpeg = MaixImageStore.toJpegBytes(imgHandle, quality)
        inst.pushJpeg(jpeg)
    }

    @JvmStatic
    fun stop(id: Int) {
        servers.remove(id)?.stop()
    }

    @JvmStatic
    fun stopAll() {
        for (s in servers.values) s.stop()
        servers.clear()
    }
}

/**
 * Audio bridge for `maix.audio.Recorder` and `maix.audio.Player`.
 */
object MaixAudioBridge {
    @Volatile
    private lateinit var appContext: Context
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @SuppressLint("MissingPermission")
    @JvmStatic
    fun startRecorder(sampleRate: Int = 16000, channels: Int = 1): Boolean {
        if (!::appContext.isInitialized) return false
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO permission not granted")
        }
        stopRecorder()
        val chCfg = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, chCfg, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, chCfg, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, 4096))
        rec.startRecording()
        recorder = rec
        return true
    }

    @JvmStatic
    fun recordBytes(numBytes: Int): ByteArray {
        val rec = recorder ?: return ByteArray(0)
        val buf = ByteArray(numBytes.coerceIn(256, 65536))
        val n = rec.read(buf, 0, buf.size)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    @JvmStatic
    fun stopRecorder() {
        try {
            recorder?.stop()
            recorder?.release()
        } catch (_: Exception) {}
        recorder = null
    }

    @JvmStatic
    fun playPcm(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1) {
        val chCfg = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, chCfg, AudioFormat.ENCODING_PCM_16BIT)
        val track = player ?: AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(chCfg)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .build().also {
                it.play()
                player = it
            }
        track.write(pcm, 0, pcm.size)
    }

    @JvmStatic
    fun stopAll() {
        stopRecorder()
        try {
            player?.stop()
            player?.release()
        } catch (_: Exception) {}
        player = null
    }
}

object NetworkUtil {
    @JvmStatic
    fun getLocalIpAddress(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }
}
