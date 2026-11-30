# MaixSnap — Snapdragon 8 Gen 3+ MaixCAM 2-Compatible Edge AI Vision Device

**MaixSnap** turns any **Snapdragon 8 Gen 3 / 8 Elite+** Android smartphone into a standalone computer vision and robotics edge-AI camera fully compatible with the **Sipeed MaixCAM 2 (`MaixPy v4`)** Python development workflow, `.mud` model format, and **Qualcomm Hexagon HTP NPU** acceleration.

---

## Key Capabilities

- **MaixPy v4 / MaixCAM 2 Compatible Python SDK (Embedded CPython via Chaquopy)**:
  - `maix.camera` — Android Camera2 high-speed ISP pipeline (rear/front/multi-lens selection, exposure, ISO, mirror/flip)
  - `maix.display` — Live phone touchscreen rendering + simultaneous MaixVision-style Web IDE & MJPEG streaming (`display.show()`, `send_to_maixvision()`)
  - `maix.image` — Native Bitmap/Canvas drawing (`draw_rect`, `draw_box`, `draw_string`, `draw_circle`, `draw_cross`, `draw_line`, `draw_keypoints`) + classical CV (`find_blobs` in CIE-LAB, `find_qrcodes`, `find_barcodes`, `find_lines`, `find_edges`, `get_statistics`)
  - `maix.nn` — Full `.mud` parser + `YOLO11`, `YOLOv8`, `YOLOv5`, `YOLO11_Pose`, `YOLOv8_Pose`, `Classifier`, and generic `NN`
  - `maix.touchscreen`, `maix.app`, `maix.time`, `maix.sys`, `maix.audio`, `maix.err`
  - `maix.uart` (USB-OTG Serial: CP210x, CH340, FTDI, PL2303, CDC-ACM), `maix.comm` (`CommProtocol` binary frames `0xAA 0xCA 0xAC 0xBB` + `CRC16_IBM` over UART or TCP port `5555`), and `maix.http.JpegStreamer` (port `8000`)
- **Snapdragon Hexagon HTP NPU Acceleration**:
  - Uses **ONNX Runtime QNN Execution Provider (`onnxruntime-android-qnn`)** targeting `libQnnHtp.so` in **Burst Mode** with FP16/INT8 and automatic **QNN Context Caching** for instant reloads.
  - Graceful fallback chain: **QNN-HTP (Hexagon NPU)** → **QNN-GPU (Adreno)** → **Android NNAPI** → **XNNPACK CPU**.
- **Built-in MaixVision-Style Web IDE & Remote CLI**:
  - Open `http://<phone-ip>:8080` in any browser (or via USB: `adb forward tcp:8080 tcp:8080 && adb forward tcp:8081 tcp:8081`).
  - Live Python code editor, `Ctrl+Enter` instant run, live WebSocket preview with virtual touchscreen click forwarding, live stdout/stderr terminal, and `/root/scripts` + `/root/models` file manager.

---

## Model Compatibility (`.axmodel` vs. Snapdragon Hexagon NPU)

MaixCAM 2 compiles models to Axera-specific `.axmodel` NPU binaries, which cannot execute directly on a Qualcomm Hexagon NPU. MaixSnap preserves **100% Python script & `.mud` compatibility** by:
1. Mapping `/root/models/...` to MaixSnap's internal virtual filesystem automatically.
2. Reading standard MaixCAM 2 `.mud` INI manifests directly.
3. Executing `.onnx` / INT8-quantized `.onnx` models on the Snapdragon Hexagon HTP NPU via QNN.
4. Automatically resolving `.mud` files referencing `.axmodel` (e.g., `yolo11n_npu.axmodel`) to a matching local `.onnx` file (`yolo11n.onnx`).

### Preparing Models with `tools/mud_converter.py`

```bash
# Export YOLO11n directly to static-shape ONNX + MaixCAM 2 .mud and push to your phone:
python3 tools/mud_converter.py export-yolo yolo11n --imgsz 640 --quantize --push http://<phone-ip>:8080

# Wrap any custom ONNX model into a .mud bundle:
python3 tools/mud_converter.py wrap-onnx my_model.onnx --model-type yolo11 --push http://<phone-ip>:8080

# Translate an existing MaixCAM 2 .axmodel .mud file to point to a Snapdragon ONNX model:
python3 tools/mud_converter.py translate-mud --mud yolo11n.mud --onnx yolo11n.onnx --push http://<phone-ip>:8080
```

### Remote Control via `tools/maixsnap_cli.py`

```bash
# Over USB ADB:
adb forward tcp:8080 tcp:8080
adb forward tcp:8081 tcp:8081

python3 tools/maixsnap_cli.py status
python3 tools/maixsnap_cli.py run my_vision_script.py
python3 tools/maixsnap_cli.py push --dir models yolo11n.onnx yolo11n.mud
python3 tools/maixsnap_cli.py backend qnn_htp
```

---

## Building the APK

```bash
chmod +x scripts/build_apk.sh
./scripts/build_apk.sh assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`.
