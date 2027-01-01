# Modelos de mão (MediaPipe → ONNX)

O rastreamento "Travar na mão" do desktop usa os modelos de mão do MediaPipe convertidos para ONNX,
embutidos em `desktopApp/src/main/resources/models/hand/` (Apache-2.0, ver `NOTICE.txt` lá).

Para regenerar:

```bash
python3 -m venv venv && . venv/bin/activate
pip install numpy onnx tflite ai-edge-litert onnxruntime pillow
curl -LO https://storage.googleapis.com/mediapipe-assets/palm_detection_full.tflite
curl -LO https://storage.googleapis.com/mediapipe-assets/hand_landmark_full.tflite
python tflite_to_onnx.py palm_detection_full.tflite palm_detection_full.onnx
python tflite_to_onnx.py hand_landmark_full.tflite hand_landmark_full.onnx
python verify.py   # compara TFLite x ONNX (precisa de algumas fotos de mãos na pasta)
```

O conversor cobre só os operadores desses dois grafos. A entrada continua NHWC float32; pesos
float16 viram inicializadores float16 + Cast (o arquivo fica do tamanho do .tflite).
