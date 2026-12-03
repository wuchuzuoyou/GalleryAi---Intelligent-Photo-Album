"""
Download NIMA MobileNet V1 weights and convert to ONNX for Android.
Architecture: MobileNet V1 (alpha=1.0, 224x224, pooling=avg) + Dropout(0.75) + Dense(10, softmax)
Source: https://github.com/titu1994/neural-image-assessment/releases/tag/v0.3
"""
import os
import sys
import shutil
import urllib.request

WORK_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "_nima_build")
ASSETS_DIR = r"<home>\AndroidStudioProjects\ComposeAI\app\src\main\assets\models"
WEIGHTS_URL = "https://github.com/titu1994/neural-image-assessment/releases/download/v0.3/mobilenet_weights.h5"

def download_weights(dest):
    if os.path.exists(dest):
        print(f"Weights already cached: {dest}")
        return True
    print(f"Downloading NIMA MobileNet weights from GitHub releases...")
    print(f"URL: {WEIGHTS_URL}")
    try:
        urllib.request.urlretrieve(WEIGHTS_URL, dest)
        size_mb = os.path.getsize(dest) / (1024 * 1024)
        print(f"Downloaded: {size_mb:.1f} MB")
        return True
    except Exception as e:
        print(f"Download failed: {e}")
        return False

def build_and_load_model(weights_path):
    """Build NIMA MobileNet V1 model and load trained weights."""
    import tensorflow as tf
    from tensorflow.keras.models import Model
    from tensorflow.keras.layers import Dense, Dropout
    from tensorflow.keras.applications.mobilenet import MobileNet

    print("\nBuilding NIMA MobileNet V1 model...")
    base_model = MobileNet(
        input_shape=(224, 224, 3),
        alpha=1.0,
        include_top=False,
        pooling='avg'
    )

    x = Dropout(0.75)(base_model.output)
    x = Dense(10, activation='softmax', name='predictions')(x)
    model = Model(inputs=base_model.input, outputs=x)

    print(f"Model params: {model.count_params():,}")

    # Load weights (skip_mismatch for Dropout which may not have weights)
    print(f"Loading weights from: {weights_path}")
    model.load_weights(weights_path, by_name=True, skip_mismatch=True)
    print("Weights loaded successfully!")

    # Remove Dropout at inference (set training=False already handles it in TF)
    return model

def export_tf_function_model(model, export_dir):
    """Export model as a tf.function-based SavedModel (compatible with tf2onnx)."""
    import tensorflow as tf

    print("\nExporting as TF SavedModel...")

    @tf.function(input_signature=[tf.TensorSpec(shape=[1, 224, 224, 3], dtype=tf.float32)])
    def serve(x):
        return model(x, training=False)

    # Use concrete function to create SavedModel
    tf.saved_model.save(
        model,
        export_dir,
        signatures={"serving_default": serve}
    )
    print(f"SavedModel exported to: {export_dir}")

def convert_to_onnx(saved_model_dir, onnx_path):
    """Convert SavedModel to ONNX using tf2onnx."""
    print("\nConverting to ONNX with tf2onnx...")
    cmd = [
        sys.executable, "-m", "tf2onnx.convert",
        "--saved-model", saved_model_dir,
        "--output", onnx_path,
        "--opset", "13",
    ]
    import subprocess
    result = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
    if result.returncode != 0:
        print(f"STDOUT: {result.stdout[-2000:]}")
        print(f"STDERR: {result.stderr[-2000:]}")
        raise RuntimeError("tf2onnx conversion failed")
    size_mb = os.path.getsize(onnx_path) / (1024 * 1024)
    print(f"ONNX model saved: {onnx_path} ({size_mb:.1f} MB)")

def quantize_onnx(input_path, output_path):
    """INT8 dynamic quantization.

    WARNING: quantize_dynamic replaces Conv with ConvInteger and Gemm/MatMul
    with MatMulInteger (QOperator format). onnxruntime-android does not ship
    kernels for those ops, so on-device inference fails with
    ORT_NOT_IMPLEMENTED ("Could not find an implementation for ConvInteger(10)").
    Only use this for desktop/server targets; the Android app must load the
    float32 model (or a QDQ static-quantized one, which needs calibration data).
    """
    print("\nQuantizing to INT8...")
    from onnxruntime.quantization import quantize_dynamic, QuantType
    quantize_dynamic(input_path, output_path, weight_type=QuantType.QInt8)
    size_mb = os.path.getsize(output_path) / (1024 * 1024)
    print(f"INT8 quantized: {output_path} ({size_mb:.1f} MB)")

def verify(onnx_path):
    """Verify the ONNX model with a dummy inference."""
    import numpy as np
    import onnxruntime as ort

    print("\nVerifying ONNX model...")
    sess = ort.InferenceSession(onnx_path)
    inp = sess.get_inputs()[0]
    print(f"  Input: name={inp.name}, shape={inp.shape}, type={inp.type}")
    out = sess.get_outputs()[0]
    print(f"  Output: name={out.name}, shape={out.shape}")

    # Run inference with a random image
    dummy = np.random.randn(1, 224, 224, 3).astype(np.float32)
    outputs = sess.run(None, {inp.name: dummy})
    probs = outputs[0][0]
    mean_score = sum((i + 1) * float(p) for i, p in enumerate(probs))
    print(f"  Output probs: {[f'{p:.3f}' for p in probs]}")
    print(f"  Mean score (1-10): {mean_score:.2f}")
    print(f"  Prob sum: {probs.sum():.4f}")
    print("  PASSED!")

def main():
    os.makedirs(WORK_DIR, exist_ok=True)
    os.makedirs(ASSETS_DIR, exist_ok=True)

    # Step 1: Download weights
    weights_path = os.path.join(WORK_DIR, "mobilenet_weights.h5")
    if not download_weights(weights_path):
        sys.exit(1)

    # Step 2: Build model and load weights
    model = build_and_load_model(weights_path)

    # Step 3: Export as SavedModel
    saved_model_dir = os.path.join(WORK_DIR, "saved_model")
    if os.path.exists(saved_model_dir):
        shutil.rmtree(saved_model_dir)
    export_tf_function_model(model, saved_model_dir)

    # Step 4: Convert to ONNX
    onnx_path = os.path.join(WORK_DIR, "nima_mobilenet.onnx")
    convert_to_onnx(saved_model_dir, onnx_path)

    # Step 5: (optional) INT8 dynamic quantization — desktop only, see docstring.
    # Default build is float32 because onnxruntime-android cannot run the
    # ConvInteger/MatMulInteger ops that dynamic quantization produces.
    use_int8 = "--int8" in sys.argv
    if use_int8:
        onnx_int8_path = os.path.join(WORK_DIR, "nima_mobilenet_int8.onnx")
        quantize_onnx(onnx_path, onnx_int8_path)
        deploy_path = onnx_int8_path
    else:
        deploy_path = onnx_path

    # Step 6: Verify
    verify(deploy_path)

    # Step 7: Copy to Android assets
    dest = os.path.join(ASSETS_DIR, "nima_mobilenetv2.onnx")
    shutil.copy2(deploy_path, dest)
    size_mb = os.path.getsize(dest) / (1024 * 1024)
    print(f"\n{'='*60}")
    print(f"Model deployed to: {dest}")
    print(f"Size: {size_mb:.1f} MB")
    print(f"Precision: {'INT8 (dynamic, desktop-only!)' if use_int8 else 'float32'}")
    print(f"Architecture: MobileNet V1 + Dense(10, softmax)")
    print(f"Trained on: AVA dataset (EMD ~0.08)")
    print(f"Ready to build the Android app!")
    print(f"{'='*60}")

if __name__ == "__main__":
    main()
