"""Build a self-contained PCM -> Kokoro voice pack graph for all three apps.

Based on Inno-Kokoro's Apache-2.0 feature recipe and style/prosody heads.
Keep the speaker weights separate from the reader. This graph runs only
during enrollment. See kokoro-credits.txt for the model attribution.
"""
import json
import struct

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper


def blend_tables(path):
    # Read only the fixed numeric tables from the hash-verified safetensors
    # checkpoint. No Python model code, pickle or optional runtime libraries.
    with path.open("rb") as f:
        length, = struct.unpack("<Q", f.read(8))
        header = json.loads(f.read(length))
        result = {}
        for name in ("blend.stats", "blend.rows", "blend.grades", "heads.tilt.weight",
                     "head.W", "head.mu", "head.sd"):
            row = header[name]
            start, end = row["data_offsets"]
            if row["dtype"] != "F32":
                raise ValueError("Unexpected voice table type")
            f.seek(8 + length + start)
            result[name] = np.frombuffer(f.read(end - start), "<f4").reshape(row["shape"])
        return result


class Graph:
    def __init__(self, source):
        self.model = onnx.load(source)
        self.graph = self.model.graph
        if ([i.name for i in self.graph.input] != ["fbank"] or
                [o.name for o in self.graph.output] != ["embedding", "style"]):
            raise ValueError("Unexpected voice encoder signature")
        self.encoder = list(self.graph.node)
        del self.graph.node[:]
        del self.graph.input[:]
        del self.graph.output[:]
        self.graph.input.append(helper.make_tensor_value_info("pcm", TensorProto.FLOAT, ["samples"]))

    def constant(self, value):
        name = f"voice_c{len(self.graph.initializer)}"
        array = np.asarray(value)
        dtype = np.int64 if array.dtype.kind in "iu" else np.float32
        self.graph.initializer.append(numpy_helper.from_array(array.astype(dtype), name))
        return name

    def op(self, kind, *args, output=None, **attributes):
        values = [v if isinstance(v, str) else self.constant(v) for v in args]
        name = output or f"voice_n{len(self.graph.node)}"
        self.graph.node.append(helper.make_node(kind, values, [name], **attributes))
        return name

    def square(self, x):
        return self.op("Mul", x, x)

    def frames(self, width, hop):
        op = self.op
        end = op("Sub", op("Size", "pcm"), width - 1)
        indices = op("Add", op("Unsqueeze", op("Range", 0, end, hop), [1]), np.arange(width))
        raw = op("Gather", "pcm", indices)
        return op("Sub", raw, op("ReduceMean", raw, [1]))

    def spectrum(self, frames, window, nfft):
        # Two fixed projections implement the real FFT with zero padding.
        # MatMul is portable to the stock mobile CPU runtime.
        phase = np.outer(np.arange(len(window)), np.arange(nfft // 2 + 1)) * (2 * np.pi / nfft)
        x = self.op("Mul", frames, window)
        return self.op("Add", self.square(self.op("MatMul", x, np.cos(phase))),
                       self.square(self.op("MatMul", x, np.sin(phase))))

    def encode(self):
        # Inno's 16 kHz Kaldi log-mel, 25 ms windows, 10 ms hop. Replicate
        # the first sample for pre-emphasis and omit Nyquist from the filters.
        op = self.op
        frames = op("Mul", self.frames(400, 160), 32768.)
        previous = op("Gather", frames, np.maximum(np.arange(400) - 1, 0), axis=1)
        power = self.spectrum(op("Sub", frames, op("Mul", previous, .97)), np.hamming(400), 512)
        edges = np.linspace(np.log1p(20 / 700), np.log1p(8000 / 700), 82)
        mel = np.log1p(np.arange(257) * 16000 / 512 / 700)
        banks = np.maximum(0, 1 - np.abs(mel[:, None] - edges[1:-1]) / (edges[1] - edges[0]))
        banks[-1] = 0
        features = op("Log", op("Max", op("MatMul", power, banks), np.finfo(np.float32).eps))
        centered = op("Sub", features, op("ReduceMean", features, [0]))
        op("Unsqueeze", centered, [0], output="fbank")
        self.graph.node.extend(self.encoder)

    def pitch(self, power, window):
        # Correct for Hann window attenuation in the autocorrelation.
        # Prefer shorter periods when harmonics have similar scores.
        op = self.op
        lags = np.arange(40, 267)  # 60–400 Hz
        phase = np.outer(np.arange(513), lags) * (2 * np.pi / 1024)
        correction = np.correlate(window, window, mode="full")[len(window)-1:]
        corr = np.cos(phase) * correction[0] / correction[lags]
        corr[[0, -1]] *= .5
        energy = op("ReduceSum", power, [1])
        ac = op("Div", op("MatMul", power, corr), op("Max", energy, 1.e-10))
        score = op("Sub", ac, .06 * np.log2(lags / 40))
        peak = op("ArgMax", score, axis=1)
        st = op("Gather", 12 * np.log2(160 / lags), peak)
        loud = op("Greater", energy, op("Max", 1., op("Mul", op("ReduceMax", energy), .008)))
        voiced = op("And", loud, op("Greater", op("ReduceMax", score, [1]), .42))
        weight = op("Cast", voiced, to=TensorProto.FLOAT)
        count = op("ReduceSum", weight, keepdims=0, output="voiced")

        def average(value, weights):
            return op("Div", op("ReduceSum", op("Mul", value, weights), keepdims=0),
                      op("Max", op("ReduceSum", weights, keepdims=0), 1.))

        center = average(st, weight)
        local = op("Less", op("Abs", op("Sub", st, center)), 7.)
        weights = op("Mul", weight, op("Cast", local, to=TensorProto.FLOAT))
        mean = average(st, weights)
        spread = op("Sqrt", average(self.square(op("Sub", st, mean)), weights))
        return mean, op("Clip", spread, 1.3, 5.), count

    def prosody(self, tables):
        op = self.op
        window = np.hanning(720)
        power = self.spectrum(self.frames(720, 320), window, 1024)
        mean, spread, count = self.pitch(power, window)

        # Brightness in dB/octave at 300–4000 Hz.
        freq = np.arange(513) * 16000 / 1024
        band = (freq > 300) & (freq < 4000)
        logf = np.log2(freq[band])
        slope = np.zeros(513)
        slope[band] = (logf - logf.mean()) * (10 / np.log(10)) / np.sum((logf - logf.mean())**2)
        spectrum = op("Log", op("Add", op("ReduceMean", power, [0]), 1.e-12))
        tilt = op("MatMul", spectrum, slope)
        brightness = op("Clip", op("Div", op("Add", tilt, 7.8), 1.8), -2.5, 2.5)
        timbre = op("Slice", "style", [0], [128], [1])
        adjusted = op("Add", timbre, op("Mul", brightness, tables["heads.tilt.weight"][:128, 0]))

        # The decoder uses the recorded speaker. For the length-dependent
        # predictor, interpolate nearby pitch contours, then apply Inno's
        # learned correction. Keep the reader's rate control independent.
        stats = tables["blend.stats"]
        distance = self.square(op("Div", op("Sub", mean, stats[:, 0]), 1.6))
        distance = op("Add", distance, self.square(op("Sub", spread, stats[:, 1])))
        penalty = np.maximum(0., 2. - tables["blend.grades"])**2
        weights = op("Softmax", op("Neg", op("Add", distance, penalty)), axis=0)
        rows = tables["blend.rows"].reshape(len(stats), -1)
        blend = op("Reshape", op("MatMul", weights, rows), [510, 128])
        features = op("Concat", op("Unsqueeze", mean, [0]), op("Unsqueeze", spread, [0]), axis=0)
        z = op("Div", op("Sub", features, tables["head.mu"]), tables["head.sd"])
        correction = op("MatMul", op("Concat", z, [1.], axis=0), tables["head.W"])
        predictor = op("Add", blend, correction)
        op("Concat", op("Expand", adjusted, [510, 128]), predictor, axis=1, output="pack")
        self.graph.output.extend([
            helper.make_tensor_value_info("pack", TensorProto.FLOAT, [510, 256]),
            helper.make_tensor_value_info(count, TensorProto.FLOAT, []),
        ])


def prepare_voice(encoder, tables, target):
    graph = Graph(encoder)
    graph.encode()
    graph.prosody(blend_tables(tables))
    onnx.checker.check_model(graph.model)
    target.write_bytes(graph.model.SerializeToString(deterministic=True))
