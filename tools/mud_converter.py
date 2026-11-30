#!/usr/bin/env python3
"""
MaixSnap Model & MUD Preparation Tool (Snapdragon 8 Gen 3+ Hexagon HTP NPU).

Features:
  1. Export standard MaixCAM 2 models (yolo11n, yolo11s, yolov8n, yolo11n-pose, etc.) to
     static-shape ONNX (opset 17) optimized for Qualcomm QNN HTP + generate matching `.mud`.
  2. Wrap any existing `.onnx` model into a MaixCAM 2-compatible `.mud` bundle.
  3. Translate an existing MaixCAM 2 `.mud` (pointing to `.axmodel`) to point to a Snapdragon `.onnx`.
  4. Optional INT8 quantization (`--quantize`) using `onnxruntime.quantization` for maximum Hexagon HTP TOPS.
  5. Optional one-step Wi-Fi/USB push directly to MaixSnap on your phone (`--push http://<ip>:8080`).
"""
import argparse
import configparser
import os
import shutil
import sys
import urllib.parse
import urllib.request
from pathlib import Path

MODEL_PRESETS = {
    "yolo11": {
        "input_type": "rgb",
        "mean": "0, 0, 0",
        "scale": "0.00392156862745098, 0.00392156862745098, 0.00392156862745098",
        "size": 640,
    },
    "yolov8": {
        "input_type": "rgb",
        "mean": "0, 0, 0",
        "scale": "0.00392156862745098, 0.00392156862745098, 0.00392156862745098",
        "size": 640,
    },
    "yolov5": {
        "input_type": "rgb",
        "mean": "0, 0, 0",
        "scale": "0.00392156862745098, 0.00392156862745098, 0.00392156862745098",
        "size": 640,
    },
    "yolo11_pose": {
        "input_type": "rgb",
        "mean": "0, 0, 0",
        "scale": "0.00392156862745098, 0.00392156862745098, 0.00392156862745098",
        "size": 640,
    },
    "classifier": {
        "input_type": "rgb",
        "mean": "123.675, 116.28, 103.53",
        "scale": "0.017124753831663668, 0.01750700280112045, 0.017429193899782137",
        "size": 224,
    },
}


def write_mud(
    mud_path: Path,
    onnx_name: str,
    model_type: str,
    input_size: int,
    labels_file: str = "",
    extra_overrides: dict | None = None,
):
    preset = MODEL_PRESETS.get(model_type, MODEL_PRESETS["yolo11"])
    lines = [
        "[basic]",
        "type = onnx",
        f"model = {onnx_name}",
        "",
        "[extra]",
        f"model_type = {model_type}",
        f"input_type = {preset['input_type']}",
        f"input_width = {input_size}",
        f"input_height = {input_size}",
        f"mean = {preset['mean']}",
        f"scale = {preset['scale']}",
    ]
    if labels_file:
        lines.append(f"labels = {labels_file}")
    if extra_overrides:
        for k, v in extra_overrides.items():
            if k not in {"model_type", "input_type", "input_width", "input_height", "mean", "scale", "labels"}:
                lines.append(f"{k} = {v}")
    mud_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"[OK] Wrote MUD manifest: {mud_path}")


def quantize_onnx_int8(src_onnx: Path, dst_onnx: Path):
    try:
        from onnxruntime.quantization import QuantType, quantize_dynamic
    except ImportError:
        print("[WARN] onnxruntime not installed; skipping INT8 quantization (FP32/FP16 ONNX still runs on QNN HTP!).")
        shutil.copy2(src_onnx, dst_onnx)
        return
    print(f"[INFO] Quantizing {src_onnx.name} -> {dst_onnx.name} (INT8)...")
    quantize_dynamic(
        model_input=str(src_onnx),
        model_output=str(dst_onnx),
        weight_type=QuantType.QUInt8,
    )
    print(f"[OK] Quantized model saved: {dst_onnx} ({dst_onnx.stat().st_size / 1e6:.2f} MB)")


def push_file(host_url: str, file_path: Path, target_dir: str = "models"):
    base = host_url.rstrip("/")
    url = f"{base}/api/file?dir={urllib.parse.quote(target_dir)}&name={urllib.parse.quote(file_path.name)}"
    data = file_path.read_bytes()
    req = urllib.request.Request(url, data=data, method="POST")
    with urllib.request.urlopen(req, timeout=120) as resp:
        print(f"[PUSH] {file_path.name} -> {base}/root/{target_dir}/{file_path.name} ({resp.status})")


def cmd_export_yolo(args):
    try:
        from ultralytics import YOLO
    except ImportError:
        print("Error: `ultralytics` is required for export-yolo. Install with: pip install ultralytics onnx", file=sys.stderr)
        sys.exit(1)

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    model_name = args.model
    print(f"[INFO] Exporting {model_name} at {args.imgsz}x{args.imgsz} (static shape, opset 17) for Snapdragon QNN HTP...")
    model = YOLO(f"{model_name}.pt" if not model_name.endswith(".pt") else model_name)
    exported = Path(model.export(format="onnx", imgsz=args.imgsz, opset=17, simplify=True, dynamic=False))

    stem = Path(model_name).stem
    target_onnx = out_dir / f"{stem}.onnx"
    if args.quantize:
        quantize_onnx_int8(exported, target_onnx)
    else:
        shutil.copy2(exported, target_onnx)

    mtype = "yolo11_pose" if "pose" in stem.lower() else ("yolov8" if "yolov8" in stem.lower() else "yolo11")
    target_mud = out_dir / f"{stem}.mud"
    write_mud(target_mud, target_onnx.name, mtype, args.imgsz)

    if args.push:
        push_file(args.push, target_onnx, "models")
        push_file(args.push, target_mud, "models")


def cmd_wrap_onnx(args):
    src = Path(args.onnx)
    if not src.exists():
        print(f"Error: ONNX file not found: {src}", file=sys.stderr)
        sys.exit(1)
    out_dir = Path(args.out_dir) if args.out_dir else src.parent
    out_dir.mkdir(parents=True, exist_ok=True)
    dst_onnx = out_dir / src.name
    if args.quantize:
        dst_onnx = out_dir / f"{src.stem}_int8.onnx"
        quantize_onnx_int8(src, dst_onnx)
    elif src.resolve() != dst_onnx.resolve():
        shutil.copy2(src, dst_onnx)

    mud_path = out_dir / f"{src.stem}.mud"
    size = args.imgsz or MODEL_PRESETS.get(args.model_type, {}).get("size", 640)
    write_mud(mud_path, dst_onnx.name, args.model_type, size, labels_file=args.labels or "")

    if args.push:
        push_file(args.push, dst_onnx, "models")
        push_file(args.push, mud_path, "models")


def cmd_translate_mud(args):
    src_mud = Path(args.mud)
    src_onnx = Path(args.onnx)
    if not src_mud.exists() or not src_onnx.exists():
        print("Error: both --mud and --onnx files must exist.", file=sys.stderr)
        sys.exit(1)
    cp = configparser.ConfigParser()
    cp.read(src_mud, encoding="utf-8")
    extra = dict(cp["extra"]) if "extra" in cp else {}
    mtype = extra.get("model_type", "yolo11")
    size = int(extra.get("input_width", args.imgsz or 640))

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    dst_onnx = out_dir / src_onnx.name
    if src_onnx.resolve() != dst_onnx.resolve():
        shutil.copy2(src_onnx, dst_onnx)
    dst_mud = out_dir / src_mud.name
    write_mud(dst_mud, dst_onnx.name, mtype, size, labels_file=extra.get("labels", ""), extra_overrides=extra)

    if args.push:
        push_file(args.push, dst_onnx, "models")
        push_file(args.push, dst_mud, "models")


def main():
    p = argparse.ArgumentParser(description="MaixSnap Model & MUD Converter for Snapdragon 8 Gen 3+ Hexagon HTP NPU")
    sub = p.add_subparsers(dest="cmd", required=True)

    p_exp = sub.add_parser("export-yolo", help="Export YOLO11/YOLOv8 weights to QNN-ready ONNX + .mud")
    p_exp.add_argument("model", help="Ultralytics model name or .pt path (e.g. yolo11n, yolo11s, yolov8n, yolo11n-pose)")
    p_exp.add_argument("--imgsz", type=int, default=640)
    p_exp.add_argument("--out-dir", default="./maixsnap_models")
    p_exp.add_argument("--quantize", action="store_true", help="Apply INT8 quantization for Hexagon HTP")
    p_exp.add_argument("--push", help="Push directly to phone Web IDE URL (e.g. http://192.168.1.50:8080)")
    p_exp.set_defaults(func=cmd_export_yolo)

    p_wrap = sub.add_parser("wrap-onnx", help="Wrap any ONNX model into a MaixCAM 2 .mud bundle")
    p_wrap.add_argument("onnx", help="Path to .onnx file")
    p_wrap.add_argument("--model-type", default="yolo11", choices=list(MODEL_PRESETS.keys()) + ["generic"])
    p_wrap.add_argument("--imgsz", type=int, default=0)
    p_wrap.add_argument("--labels", default="")
    p_wrap.add_argument("--out-dir", default="")
    p_wrap.add_argument("--quantize", action="store_true")
    p_wrap.add_argument("--push", help="Push directly to phone Web IDE URL")
    p_wrap.set_defaults(func=cmd_wrap_onnx)

    p_tr = sub.add_parser("translate-mud", help="Translate an existing MaixCAM 2 .axmodel .mud to use an .onnx model")
    p_tr.add_argument("--mud", required=True, help="Existing MaixCAM 2 .mud file")
    p_tr.add_argument("--onnx", required=True, help="Matching .onnx weights")
    p_tr.add_argument("--imgsz", type=int, default=640)
    p_tr.add_argument("--out-dir", default="./maixsnap_models")
    p_tr.add_argument("--push", help="Push directly to phone Web IDE URL")
    p_tr.set_defaults(func=cmd_translate_mud)

    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
