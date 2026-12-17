#!/usr/bin/env python3
"""
Export YOLOv8n (PyTorch) to ONNX for the Android app.

    pip install ultralytics
    python convert_model.py

Writes android/app/src/main/assets/yolov8n.onnx, which YoloOnnxDetector.kt loads at runtime.
The app expects: input [1, 3, 640, 640] float32, output [1, 84, 8400] float32.
"""

import shutil
import sys
from pathlib import Path

ASSET_PATH = Path("android/app/src/main/assets/yolov8n.onnx")

try:
    from ultralytics import YOLO
except ImportError:
    sys.exit("ultralytics is not installed. Run: pip install ultralytics")

model = YOLO("yolov8n.pt")
exported = Path(model.export(format="onnx", imgsz=640, simplify=True, opset=12))

ASSET_PATH.parent.mkdir(parents=True, exist_ok=True)
shutil.copy(exported, ASSET_PATH)
print(f"Wrote {ASSET_PATH} ({ASSET_PATH.stat().st_size / 1e6:.1f} MB)")
