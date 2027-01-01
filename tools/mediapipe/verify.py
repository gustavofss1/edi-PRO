import os

import numpy as np, onnxruntime as ort
from ai_edge_litert.interpreter import Interpreter
from PIL import Image
rng=np.random.default_rng(0)
for n,size in [('palm_detection_full',192),('palm_detection_lite',192),('hand_landmark_full',224),('hand_landmark_lite',224)]:
    if not (os.path.exists(n+'.tflite') and os.path.exists(n+'.onnx')):
        continue
    it=Interpreter(model_path=n+'.tflite'); it.allocate_tensors()
    ind=it.get_input_details()[0]; outd=it.get_output_details()
    sess=ort.InferenceSession(n+'.onnx', providers=['CPUExecutionProvider'])
    worst={}
    imgs=[rng.random((1,size,size,3),dtype=np.float32) for _ in range(2)]
    for f in [f for f in sorted(os.listdir('.')) if f.lower().endswith(('.jpg','.png'))]:
        im=Image.open(f).convert('RGB').resize((size,size))
        imgs.append((np.asarray(im,np.float32)/255.0)[None])
    for x in imgs:
        it.set_tensor(ind['index'],x); it.invoke()
        ref={d['name']:it.get_tensor(d['index']) for d in outd}
        got=dict(zip([o.name for o in sess.get_outputs()], sess.run(None,{sess.get_inputs()[0].name:x})))
        for k,v in ref.items():
            kk=k if k in got else [g for g in got if g.endswith(k.split(':')[-1])][0]
            d=float(np.max(np.abs(v-got[kk]))); worst[k]=max(worst.get(k,0),d)
    print(n, {k:round(v,6) for k,v in worst.items()}, 'outs', [(d['name'],d['shape'].tolist()) for d in outd])
