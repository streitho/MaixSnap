package com.maixsnap.python

import com.maixsnap.vision.VirtualFs
import java.io.File

/**
 * Seeds the virtual MaixCAM 2 filesystem (`/root/scripts` and `/root/models`)
 * with ready-to-run MaixPy v4 example scripts and sample `.mud` model manifests.
 */
object DefaultWorkspaceSeed {

    fun seedIfEmpty() {
        val scriptsDir = VirtualFs.scriptsDir()
        val modelsDir = VirtualFs.modelsDir()

        val scripts = mapOf(
            "01_camera_hud.py" to """
                from maix import camera, display, image, touchscreen, time, app, sys

                cam = camera.Camera(640, 480)
                disp = display.Display()
                ts = touchscreen.TouchScreen()

                print("Device:", sys.device_name(), "IP:", sys.ip_address())
                print("NPU Info:", sys.npu_info())

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    tx, ty, pressed = ts.read()
                    if pressed:
                        img.draw_cross(tx, ty, image.COLOR_CYAN, size=14, thickness=2)
                        img.draw_circle(tx, ty, 24, image.COLOR_CYAN, thickness=2)
                        img.draw_string(tx + 12, max(10, ty - 24), f"({tx},{ty})", image.COLOR_CYAN)

                    fps = time.fps_end()
                    img.draw_rect(8, 8, 290, 56, image.Color(12, 18, 28, 190), thickness=-1)
                    img.draw_string(16, 14, f"MaixSnap | {fps:4.1f} FPS", image.COLOR_GREEN, scale=1.1, thickness=2)
                    img.draw_string(16, 38, f"SoC: {sys.device_id()}  Touch screen!", image.COLOR_WHITE, scale=0.85)
                    disp.show(img)
            """.trimIndent(),

            "02_yolo11_detect.py" to """
                from maix import camera, display, image, nn, time, app

                # Exact MaixCAM 2 API! MaixSnap maps /root/models/yolo11n.mud -> Snapdragon Hexagon HTP NPU
                detector = nn.YOLO11(model="/root/models/yolo11n.mud", dual_buff=True)
                cam = camera.Camera(detector.input_width(), detector.input_height(), detector.input_format())
                disp = display.Display()

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    objs = detector.detect(img, conf_th=0.45, iou_th=0.45)
                    for obj in objs:
                        img.draw_rect(obj.x, obj.y, obj.w, obj.h, color=image.COLOR_RED, thickness=2)
                        label = detector.labels[obj.class_id] if obj.class_id < len(detector.labels) else str(obj.class_id)
                        msg = f"{label}: {obj.score:.2f}"
                        img.draw_string(obj.x, max(4, obj.y - 20), msg, color=image.COLOR_YELLOW, scale=0.95, thickness=2)

                    fps = time.fps_end()
                    img.draw_string(10, 10, f"YOLO11 {detector.backend} | {fps:4.1f} FPS | {len(objs)} objs", image.COLOR_GREEN, scale=0.95, thickness=2)
                    disp.show(img)
            """.trimIndent(),

            "03_mobilenet_classify.py" to """
                from maix import camera, display, image, nn, time, app

                classifier = nn.Classifier(model="/root/models/mobilenetv2.mud", dual_buff=True)
                cam = camera.Camera(640, 480)
                disp = display.Display()

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    res = classifier.classify(img, top_k=3)
                    fps = time.fps_end()
                    img.draw_rect(8, 8, 360, 96, image.Color(10, 15, 25, 200), thickness=-1)
                    img.draw_string(16, 14, f"Classifier ({classifier.backend}) {fps:.1f} FPS", image.COLOR_CYAN, scale=0.9)
                    for rank, (idx, prob) in enumerate(res):
                        name = classifier.labels[idx] if idx < len(classifier.labels) else f"class_{idx}"
                        img.draw_string(16, 36 + rank * 20, f"#{rank+1} {name}: {prob*100:5.1f}%", image.COLOR_GREEN if rank == 0 else image.COLOR_WHITE, scale=0.85)
                    disp.show(img)
            """.trimIndent(),

            "04_color_blob_tracker.py" to """
                from maix import camera, display, image, time, app

                cam = camera.Camera(640, 480)
                disp = display.Display()

                # LAB color thresholds: Red objects (L: 25..95, A: 28..127, B: 5..127)
                RED_THRESHOLD = [(25, 95, 28, 127, 5, 127)]

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    blobs = img.find_blobs(RED_THRESHOLD, x_stride=4, y_stride=4, area_threshold=400, pixels_threshold=300, merge=True, margin=15)
                    for b in blobs:
                        img.draw_rect(b.x(), b.y(), b.w(), b.h(), image.COLOR_RED, thickness=2)
                        img.draw_cross(b.cx(), b.cy(), image.COLOR_YELLOW, size=8, thickness=2)
                        img.draw_string(b.x(), max(4, b.y() - 18), f"({b.cx()},{b.cy()}) px={b.pixels()}", image.COLOR_YELLOW, scale=0.85)

                    fps = time.fps_end()
                    img.draw_string(10, 10, f"LAB Blob Tracker | {fps:4.1f} FPS | {len(blobs)} blobs", image.COLOR_GREEN, scale=0.95, thickness=2)
                    disp.show(img)
            """.trimIndent(),

            "05_qr_barcode_scanner.py" to """
                from maix import camera, display, image, time, app

                cam = camera.Camera(640, 480)
                disp = display.Display()

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    qrs = img.find_qrcodes()
                    for qr in qrs:
                        img.draw_rect(qr.x(), qr.y(), qr.w(), qr.h(), image.COLOR_GREEN, thickness=3)
                        img.draw_string(qr.x(), max(8, qr.y() - 22), qr.payload(), image.COLOR_YELLOW, scale=1.0, thickness=2)
                        print("QR:", qr.payload())

                    fps = time.fps_end()
                    img.draw_string(10, 10, f"QR Scanner | {fps:4.1f} FPS | Found: {len(qrs)}", image.COLOR_CYAN, scale=0.95, thickness=2)
                    disp.show(img)
            """.trimIndent(),

            "06_robotics_comm_protocol.py" to """
                import struct
                from maix import camera, display, image, comm, http, time, app

                # Starts Maix CommProtocol TCP server on port 5555 (switch method="uart" for USB-OTG serial!)
                proto = comm.CommProtocol(method="tcp", tcp_port=5555)
                streamer = http.JpegStreamer(port=8000)
                cam = camera.Camera(640, 480)
                disp = display.Display()

                BLUE_THRESHOLD = [(20, 90, -25, 25, -128, -25)]

                while not app.need_exit():
                    time.fps_start()
                    img = cam.read()
                    if img is None:
                        continue

                    blobs = img.find_blobs(BLUE_THRESHOLD, x_stride=4, y_stride=4, area_threshold=500, merge=True)
                    if blobs:
                        biggest = max(blobs, key=lambda b: b.area())
                        img.draw_rect(biggest.x(), biggest.y(), biggest.w(), biggest.h(), image.COLOR_CYAN, thickness=2)
                        img.draw_cross(biggest.cx(), biggest.cy(), image.COLOR_YELLOW, size=10, thickness=2)
                        # Send target (cx, cy, w, h) packed as Maix binary protocol frame (cmd=0x01)
                        payload = struct.pack("<HHHH", biggest.cx(), biggest.cy(), biggest.w(), biggest.h())
                        proto.report(0x01, payload)

                    msg = proto.get_msg(timeout=1)
                    if msg is not None:
                        print("Received Maix frame:", msg)
                        proto.resp_ok(msg.cmd, b"OK")

                    fps = time.fps_end()
                    img.draw_string(10, 10, f"Comm TCP:5555 + MJPEG:8000 | {fps:4.1f} FPS", image.COLOR_GREEN, scale=0.9)
                    disp.show(img)
                    streamer.write(img, quality=75)
            """.trimIndent()
        )

        for ((name, content) in scripts) {
            val f = File(scriptsDir, name)
            if (!f.exists()) f.writeText(content + "\n")
        }

        // Seed MaixCAM 2-compatible .mud manifests
        val muds = mapOf(
            "yolo11n.mud" to """
                [basic]
                type = onnx
                model = yolo11n.onnx

                [extra]
                model_type = yolo11
                input_type = rgb
                input_width = 640
                input_height = 640
                mean = 0, 0, 0
                scale = 0.00392156862745098, 0.00392156862745098, 0.00392156862745098
            """.trimIndent(),

            "yolov8n.mud" to """
                [basic]
                type = onnx
                model = yolov8n.onnx

                [extra]
                model_type = yolov8
                input_type = rgb
                input_width = 640
                input_height = 640
                mean = 0, 0, 0
                scale = 0.00392156862745098, 0.00392156862745098, 0.00392156862745098
            """.trimIndent(),

            "mobilenetv2.mud" to """
                [basic]
                type = onnx
                model = mobilenetv2.onnx

                [extra]
                model_type = classifier
                input_type = rgb
                input_width = 224
                input_height = 224
                mean = 123.675, 116.28, 103.53
                scale = 0.017124753831663668, 0.01750700280112045, 0.017429193899782137
            """.trimIndent()
        )

        for ((name, content) in muds) {
            val f = File(modelsDir, name)
            if (!f.exists()) f.writeText(content + "\n")
        }
    }
}
