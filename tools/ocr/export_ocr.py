"""Fold batch norms and export the word recognizer with standard LiteRT Conv2D operators."""
import argparse
from pathlib import Path

import flatbuffers
import numpy as np
import tflite as t
import torch
from torch import nn
from train_ocr import HEIGHT, network

# The network is fully convolutional. Export a longer sequence than the training
# crops to recognize unbroken technical terms without squeezing their glyphs.
WIDTH = 257


def export(weights, target):
    model = network()
    model.load_state_dict(torch.load(weights, map_location="cpu", weights_only=True))
    model.eval()
    builder = flatbuffers.Builder(1024 * 1024)
    tensors, ops, buffers = [], [], []

    def ints(values):
        return builder.CreateNumpyVector(np.array(values, dtype=np.int32))

    def offsets(items):
        builder.StartVector(4, len(items), 4)
        for item in reversed(items):
            builder.PrependUOffsetTRelative(item)
        return builder.EndVector()

    def buffer(array=None):
        raw = builder.CreateByteVector(array.astype('<f4').tobytes()) if array is not None else 0
        t.BufferStart(builder)
        if raw:
            t.BufferAddData(builder, raw)
        buffers.append(t.BufferEnd(builder))
        return len(buffers) - 1

    def tensor(label, shape, data=None):
        idx = buffer(data) if data is not None else 0
        dimensions = ints(shape)
        name = builder.CreateString(label)
        t.TensorStart(builder)
        t.TensorAddName(builder, name)
        t.TensorAddShape(builder, dimensions)
        t.TensorAddType(builder, t.TensorType.FLOAT32)
        t.TensorAddBuffer(builder, idx)
        tensors.append(t.TensorEnd(builder))
        return len(tensors) - 1

    buffer()
    width = WIDTH
    x = tensor("ink", [1, 1, width, HEIGHT])
    for i, conv in enumerate(model):
        if not isinstance(conv, nn.Conv1d):
            continue
        relu = i < len(model)-1
        if relu:
            conv = nn.utils.fuse_conv_bn_eval(conv, model[i+1])
        stride = conv.stride[0]
        width = (width+stride-1) // stride
        kernel = conv.weight.detach().numpy().transpose(0, 2, 1)[:, None, :, :]
        bias = conv.bias.detach().numpy()
        w = tensor(f'k{i}', kernel.shape, kernel)
        b = tensor(f'b{i}', bias.shape, bias)
        out = tensor(f'layer{i}', [1, 1, width, conv.out_channels])
        t.Conv2DOptionsStart(builder)
        t.Conv2DOptionsAddPadding(builder, t.Padding.SAME)
        t.Conv2DOptionsAddStrideW(builder, stride)
        t.Conv2DOptionsAddStrideH(builder, 1)
        t.Conv2DOptionsAddFusedActivationFunction(builder, t.ActivationFunctionType.RELU if relu else 0)
        options = t.Conv2DOptionsEnd(builder)
        inputs, outputs = ints([x, w, b]), ints([out])
        t.OperatorStart(builder)
        t.OperatorAddOpcodeIndex(builder, 0)
        t.OperatorAddInputs(builder, inputs)
        t.OperatorAddOutputs(builder, outputs)
        t.OperatorAddBuiltinOptionsType(builder, t.BuiltinOptions.Conv2DOptions)
        t.OperatorAddBuiltinOptions(builder, options)
        ops.append(t.OperatorEnd(builder))
        x = out

    t.OperatorCodeStart(builder)
    t.OperatorCodeAddDeprecatedBuiltinCode(builder, t.BuiltinOperator.CONV_2D)
    t.OperatorCodeAddBuiltinCode(builder, t.BuiltinOperator.CONV_2D)
    t.OperatorCodeAddVersion(builder, 1)
    code = t.OperatorCodeEnd(builder)
    inputs, outputs = ints([0]), ints([x])
    tensors, ops = offsets(tensors), offsets(ops)
    name = builder.CreateString('Latin word')
    t.SubGraphStart(builder)
    t.SubGraphAddTensors(builder, tensors)
    t.SubGraphAddOperators(builder, ops)
    t.SubGraphAddInputs(builder, inputs)
    t.SubGraphAddOutputs(builder, outputs)
    t.SubGraphAddName(builder, name)
    graph = t.SubGraphEnd(builder)
    codes, graphs, buffers = offsets([code]), offsets([graph]), offsets(buffers)
    description = builder.CreateString("InkIndex printed Latin word CTC")
    t.ModelStart(builder)
    t.ModelAddVersion(builder, 3)
    t.ModelAddOperatorCodes(builder, codes)
    t.ModelAddSubgraphs(builder, graphs)
    t.ModelAddDescription(builder, description)
    t.ModelAddBuffers(builder, buffers)
    builder.Finish(t.ModelEnd(builder), file_identifier=b'TFL3')
    target.parent.mkdir(exist_ok=True, parents=True)
    target.write_bytes(builder.Output())
    print(target, target.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("weights", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    export(args.weights, args.output)
