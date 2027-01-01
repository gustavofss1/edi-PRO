"""Minimal TFLite -> ONNX converter for the MediaPipe palm detector and hand landmark models.

Only the ops these two graphs use are supported. float16 weights (DEQUANTIZE) are folded into
float16 initializers followed by a Cast, so the ONNX file stays about as small as the .tflite.
The ONNX model keeps the TFLite contract: NHWC float32 input, same output names and shapes.
"""
import sys

import numpy as np
import onnx
import tflite
from onnx import TensorProto, helper, numpy_helper

OPNAMES = {v: k for k, v in tflite.BuiltinOperator.__dict__.items() if not k.startswith("_")}


def opname(model, op):
    oc = model.OperatorCodes(op.OpcodeIndex())
    return OPNAMES[max(oc.BuiltinCode(), oc.DeprecatedBuiltinCode())]


TFL_DTYPES = {0: np.float32, 1: np.float16, 2: np.int32, 3: np.uint8, 4: np.int64, 9: np.int8}


class Converter:
    def __init__(self, path):
        buf = open(path, "rb").read()
        self.m = tflite.Model.GetRootAsModel(buf, 0)
        self.g = self.m.Subgraphs(0)
        self.nodes = []
        self.inits = []
        self.consts = {}  # tensor index -> numpy (float32 or int)
        self.names = {}  # tensor index -> onnx value name
        self.layout = {}  # tensor index -> 'NCHW' (4-D activation) or 'PLAIN'
        self.uid = 0

    def t(self, i):
        return self.g.Tensors(i)

    def shape(self, i):
        return self.t(i).ShapeAsNumpy().tolist()

    def tname(self, i):
        return self.t(i).Name().decode()

    def const_of(self, i):
        if i in self.consts:
            return self.consts[i]
        tensor = self.t(i)
        b = self.m.Buffers(tensor.Buffer())
        if b is None or b.DataLength() == 0:
            return None
        raw = b.DataAsNumpy().tobytes()
        arr = np.frombuffer(raw, dtype=TFL_DTYPES[tensor.Type()]).reshape(self.shape(i))
        self.consts[i] = arr
        return arr

    def fresh(self, base):
        self.uid += 1
        return f"{base}__{self.uid}"

    def add_init(self, arr, base, keep_fp16=True):
        name = self.fresh(base)
        if arr.dtype == np.float16 and keep_fp16:
            self.inits.append(numpy_helper.from_array(arr, name + "_fp16"))
            self.nodes.append(helper.make_node("Cast", [name + "_fp16"], [name], to=TensorProto.FLOAT))
        else:
            self.inits.append(numpy_helper.from_array(arr, name))
        return name

    def act(self, out_name, fused, base):
        # tflite ActivationFunctionType: 0 NONE, 1 RELU, 2 RELU_N1_TO_1, 3 RELU6, 4 TANH
        if fused == 0:
            return out_name
        nn = self.fresh(base + "_act")
        if fused == 1:
            self.nodes.append(helper.make_node("Relu", [out_name], [nn]))
        elif fused == 3:
            lo = self.add_init(np.array(0.0, np.float32), "zero")
            hi = self.add_init(np.array(6.0, np.float32), "six")
            self.nodes.append(helper.make_node("Clip", [out_name, lo, hi], [nn]))
        else:
            raise NotImplementedError(f"fused activation {fused}")
        return nn

    def convert(self):
        g = self.g
        inputs, outputs = [], []
        for k in range(g.InputsLength()):
            ti = g.Inputs(k)
            shp = self.shape(ti)
            nm = self.tname(ti)
            inputs.append(helper.make_tensor_value_info(nm, TensorProto.FLOAT, shp))
            if len(shp) == 4:
                nchw = self.fresh("input_nchw")
                self.nodes.append(helper.make_node("Transpose", [nm], [nchw], perm=[0, 3, 1, 2]))
                self.names[ti] = nchw
                self.layout[ti] = "NCHW"
            else:
                self.names[ti] = nm
                self.layout[ti] = "PLAIN"

        for oi in range(g.OperatorsLength()):
            op = g.Operators(oi)
            name = opname(self.m, op)
            ins = [op.Inputs(k) for k in range(op.InputsLength())]
            outs = [op.Outputs(k) for k in range(op.OutputsLength())]
            getattr(self, "op_" + name)(op, ins, outs)

        for k in range(g.OutputsLength()):
            ti = g.Outputs(k)
            nm = self.tname(ti)
            shp = self.shape(ti)
            src = self.names[ti]
            if self.layout.get(ti) == "NCHW":
                self.nodes.append(helper.make_node("Transpose", [src], [nm], perm=[0, 2, 3, 1]))
            else:
                self.nodes.append(helper.make_node("Identity", [src], [nm]))
            outputs.append(helper.make_tensor_value_info(nm, TensorProto.FLOAT, shp))

        graph = helper.make_graph(self.nodes, "mediapipe_converted", inputs, outputs, self.inits)
        model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], producer_name="edipro-tflite2onnx")
        model.ir_version = 8
        onnx.checker.check_model(model)
        return model

    # ---- ops ----
    def op_DEQUANTIZE(self, op, ins, outs):
        src = self.const_of(ins[0])
        assert src is not None and src.dtype == np.float16, "only fp16 constant dequantize supported"
        self.consts[outs[0]] = src  # keep fp16; initializers get a Cast
        self.layout[outs[0]] = "CONST"

    def _weights(self, i):
        w = self.const_of(i)
        assert w is not None, f"weights for tensor {i} not constant"
        return w

    def op_CONV_2D(self, op, ins, outs):
        o = tflite.Conv2DOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        w = self._weights(ins[1])  # [O, KH, KW, I]
        wn = self.add_init(np.ascontiguousarray(w.transpose(0, 3, 1, 2)), "conv_w")
        args = [self.names[ins[0]], wn]
        if len(ins) > 2 and ins[2] >= 0:
            args.append(self.add_init(self._weights(ins[2]), "conv_b"))
        out = self.fresh("conv")
        self.nodes.append(helper.make_node(
            "Conv", args, [out], strides=[o.StrideH(), o.StrideW()],
            dilations=[o.DilationHFactor(), o.DilationWFactor()],
            auto_pad="SAME_UPPER" if o.Padding() == 0 else "VALID",
            kernel_shape=[w.shape[1], w.shape[2]]))
        self.names[outs[0]] = self.act(out, o.FusedActivationFunction(), "conv")
        self.layout[outs[0]] = "NCHW"

    def op_DEPTHWISE_CONV_2D(self, op, ins, outs):
        o = tflite.DepthwiseConv2DOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        w = self._weights(ins[1])  # [1, KH, KW, O]
        in_c = self.shape(ins[0])[3]
        wn = self.add_init(np.ascontiguousarray(w.transpose(3, 0, 1, 2)), "dw_w")  # [O, 1, KH, KW]
        args = [self.names[ins[0]], wn]
        if len(ins) > 2 and ins[2] >= 0:
            args.append(self.add_init(self._weights(ins[2]), "dw_b"))
        out = self.fresh("dwconv")
        self.nodes.append(helper.make_node(
            "Conv", args, [out], strides=[o.StrideH(), o.StrideW()],
            dilations=[o.DilationHFactor(), o.DilationWFactor()],
            auto_pad="SAME_UPPER" if o.Padding() == 0 else "VALID",
            kernel_shape=[w.shape[1], w.shape[2]], group=in_c))
        self.names[outs[0]] = self.act(out, o.FusedActivationFunction(), "dw")
        self.layout[outs[0]] = "NCHW"

    def op_PRELU(self, op, ins, outs):
        a = self._weights(ins[1])
        c = a.shape[-1]
        an = self.add_init(np.ascontiguousarray(a.reshape(c, 1, 1)), "prelu_a")
        out = self.fresh("prelu")
        self.nodes.append(helper.make_node("PRelu", [self.names[ins[0]], an], [out]))
        self.names[outs[0]] = out
        self.layout[outs[0]] = "NCHW"

    def op_ADD(self, op, ins, outs):
        o = tflite.AddOptions()
        fused = 0
        if op.BuiltinOptions() is not None:
            o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
            fused = o.FusedActivationFunction()
        args = []
        for i in ins:
            if i in self.names:
                args.append(self.names[i])
            else:
                c = self._weights(i)
                if self.layout.get(ins[0]) == "NCHW" and c.ndim == 4:
                    c = c.transpose(0, 3, 1, 2)
                elif self.layout.get(ins[0]) == "NCHW" and c.ndim in (1, 3):
                    c = c.reshape(-1, 1, 1)
                args.append(self.add_init(np.ascontiguousarray(c), "add_c"))
        out = self.fresh("add")
        self.nodes.append(helper.make_node("Add", args, [out]))
        self.names[outs[0]] = self.act(out, fused, "add")
        self.layout[outs[0]] = self.layout.get(ins[0], "NCHW")

    def op_MAX_POOL_2D(self, op, ins, outs):
        o = tflite.Pool2DOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        out = self.fresh("maxpool")
        self.nodes.append(helper.make_node(
            "MaxPool", [self.names[ins[0]]], [out], kernel_shape=[o.FilterHeight(), o.FilterWidth()],
            strides=[o.StrideH(), o.StrideW()], auto_pad="SAME_UPPER" if o.Padding() == 0 else "VALID"))
        self.names[outs[0]] = self.act(out, o.FusedActivationFunction(), "pool")
        self.layout[outs[0]] = "NCHW"

    def op_PAD(self, op, ins, outs):
        p = self.const_of(ins[1]).astype(np.int64)  # [[N0,N1],[H0,H1],[W0,W1],[C0,C1]] in NHWC
        begins = [p[0, 0], p[3, 0], p[1, 0], p[2, 0]]
        ends = [p[0, 1], p[3, 1], p[1, 1], p[2, 1]]
        pn = self.add_init(np.array(begins + ends, np.int64), "pads")
        out = self.fresh("pad")
        self.nodes.append(helper.make_node("Pad", [self.names[ins[0]], pn], [out], mode="constant"))
        self.names[outs[0]] = out
        self.layout[outs[0]] = "NCHW"

    def op_RESIZE_BILINEAR(self, op, ins, outs):
        o = tflite.ResizeBilinearOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        size = self.const_of(ins[1]).astype(np.int64)
        n, h, w, c = self.shape(ins[0])
        sizes = self.add_init(np.array([n, c, size[0], size[1]], np.int64), "sizes")
        mode = "align_corners" if o.AlignCorners() else ("half_pixel" if o.HalfPixelCenters() else "asymmetric")
        out = self.fresh("resize")
        self.nodes.append(helper.make_node("Resize", [self.names[ins[0]], "", "", sizes], [out],
                                           mode="linear", coordinate_transformation_mode=mode))
        self.names[outs[0]] = out
        self.layout[outs[0]] = "NCHW"

    def op_RESHAPE(self, op, ins, outs):
        src = self.names[ins[0]]
        if self.layout.get(ins[0]) == "NCHW":
            nhwc = self.fresh("to_nhwc")
            self.nodes.append(helper.make_node("Transpose", [src], [nhwc], perm=[0, 2, 3, 1]))
            src = nhwc
        new_shape = self.shape(outs[0])
        sn = self.add_init(np.array(new_shape, np.int64), "shape")
        out = self.fresh("reshape")
        self.nodes.append(helper.make_node("Reshape", [src, sn], [out]))
        self.names[outs[0]] = out
        self.layout[outs[0]] = "PLAIN"

    def op_CONCATENATION(self, op, ins, outs):
        o = tflite.ConcatenationOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        axis = o.Axis()
        lay = self.layout.get(ins[0])
        if lay == "NCHW":
            axis = {0: 0, 1: 2, 2: 3, 3: 1, -1: 1}[axis]
        out = self.fresh("concat")
        self.nodes.append(helper.make_node("Concat", [self.names[i] for i in ins], [out], axis=axis))
        self.names[outs[0]] = self.act(out, o.FusedActivationFunction(), "concat")
        self.layout[outs[0]] = lay

    def op_MEAN(self, op, ins, outs):
        o = tflite.ReducerOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        axes = self.const_of(ins[1]).astype(np.int64).reshape(-1).tolist()
        assert self.layout.get(ins[0]) == "NCHW"
        mapped = sorted({0: 0, 1: 2, 2: 3, 3: 1}[a] for a in axes)
        out = self.fresh("mean")
        keep = 1 if o.KeepDims() else 0
        self.nodes.append(helper.make_node("ReduceMean", [self.names[ins[0]]], [out], axes=mapped, keepdims=keep))
        self.names[outs[0]] = out
        self.layout[outs[0]] = "NCHW" if keep else "PLAIN"
        assert keep == 0 or mapped == [2, 3]

    def op_FULLY_CONNECTED(self, op, ins, outs):
        o = tflite.FullyConnectedOptions()
        o.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
        src = self.names[ins[0]]
        if self.layout.get(ins[0]) == "NCHW":
            flat = self.fresh("flatten")
            self.nodes.append(helper.make_node("Flatten", [src], [flat], axis=1))
            src = flat
        w = self._weights(ins[1])  # [O, I]
        args = [src, self.add_init(w, "fc_w")]
        if len(ins) > 2 and ins[2] >= 0:
            args.append(self.add_init(self._weights(ins[2]), "fc_b"))
        out = self.fresh("fc")
        self.nodes.append(helper.make_node("Gemm", args, [out], transB=1))
        self.names[outs[0]] = self.act(out, o.FusedActivationFunction(), "fc")
        self.layout[outs[0]] = "PLAIN"

    def op_LOGISTIC(self, op, ins, outs):
        out = self.fresh("sigmoid")
        self.nodes.append(helper.make_node("Sigmoid", [self.names[ins[0]]], [out]))
        self.names[outs[0]] = out
        self.layout[outs[0]] = self.layout.get(ins[0], "PLAIN")


if __name__ == "__main__":
    src, dst = sys.argv[1], sys.argv[2]
    model = Converter(src).convert()
    onnx.save(model, dst)
    print("saved", dst)
