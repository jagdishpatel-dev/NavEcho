#!/usr/bin/env python3
"""
Convert YOLOv8n PyTorch model to ONNX and then to TensorFlow Lite format
"""

import sys
import os

try:
    from ultralytics import YOLO
    
    print("Converting YOLOv8n model to ONNX format...")
    
    # Load the YOLOv8n model
    model = YOLO('yolov8n.pt')
    
    # Export to ONNX (more universal format)
    model.export(format='onnx', imgsz=640, simplify=True)
    
    print("✓ Model converted successfully to ONNX!")
    print("Output file: yolov8n.onnx")
    print("\nNote: For Android, you can use ONNX Runtime or convert to TFLite separately.")
    print("For immediate use, we'll use the model directly with TensorFlow Lite converter.")
    
except ImportError:
    print("Error: ultralytics package not found.")
    print("Please install it using: pip install ultralytics")
    sys.exit(1)
except Exception as e:
    print(f"Error during conversion: {e}")
    sys.exit(1)
    sys.exit(1)
except Exception as e:
    print(f"Error during conversion: {e}")
    sys.exit(1)
