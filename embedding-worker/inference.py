"""Tokenizacja E5 i inferencja CPU."""

from contextlib import contextmanager
import os
from threading import Timer
import unicodedata

import numpy as np

from artifacts import DIMENSIONS, MAX_TOKENS, MODEL_FILE, verify

PREFIX = {"QUERY": "query: ", "PASSAGE": "passage: "}
MAX_CHARS = 4000
KNOWN_INPUTS = {"input_ids", "attention_mask", "token_type_ids"}


def normalize(text):
    if not isinstance(text, str) or len(text) > MAX_CHARS:
        raise ValueError("invalid input")
    text = " ".join(unicodedata.normalize("NFC", text).split())
    if not any(char.isalnum() for char in text) or len(text) > MAX_CHARS:
        raise ValueError("empty input")
    if any(unicodedata.category(char) in {"Cc", "Cs"} for char in text):
        raise ValueError("invalid character")
    return text


@contextmanager
def process_deadline(seconds, expire=lambda: os._exit(124)):
    watchdog = Timer(seconds, expire)
    watchdog.daemon = True
    watchdog.start()
    try:
        yield
    finally:
        watchdog.cancel()


def pool(hidden, attention):
    if attention.ndim != 2 or attention.shape[0] != 1 or hidden.shape != (1, attention.shape[1], DIMENSIONS):
        raise ValueError("invalid tensor shape")
    if not np.isfinite(hidden).all() or not np.isin(attention, (0, 1)).all() or not attention.any():
        raise ValueError("invalid tensor")
    mean = hidden[0, attention[0].astype(bool)].mean(axis=0, dtype=np.float64)
    norm = np.linalg.norm(mean)
    if not np.isfinite(norm) or norm <= 0:
        raise ValueError("invalid vector norm")
    return (mean / norm).tolist()


class Model:
    def __init__(self, path):
        self.identity = verify(path)
        from tokenizers import Tokenizer
        import onnxruntime as ort

        self.tokenizer = Tokenizer.from_file(str(path / "tokenizer.json"))
        self.tokenizer.no_padding()
        self.tokenizer.enable_truncation(max_length=MAX_TOKENS, direction="right")
        options = ort.SessionOptions()
        options.intra_op_num_threads = 1
        options.inter_op_num_threads = 1
        options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
        options.enable_cpu_mem_arena = False
        options.enable_mem_pattern = False
        self.session = ort.InferenceSession(str(path / MODEL_FILE), sess_options=options,
                                            providers=["CPUExecutionProvider"])
        self.session.disable_fallback()
        if self.session.get_providers() != ["CPUExecutionProvider"]:
            raise ValueError("invalid execution provider")
        self.inputs = self.validate_graph(self.session.get_inputs(), self.session.get_outputs())

    @staticmethod
    def validate_graph(inputs, outputs):
        names = {node.name for node in inputs}
        if not {"input_ids", "attention_mask"} <= names <= KNOWN_INPUTS:
            raise ValueError("unknown graph input")
        for node in inputs:
            if node.type != "tensor(int64)" or len(node.shape) != 2:
                raise ValueError("invalid graph input")
            if isinstance(node.shape[0], int) and node.shape[0] != 1 or isinstance(node.shape[1], int):
                raise ValueError("unsupported fixed input shape")
        hidden = next((node for node in outputs if node.name == "last_hidden_state"), None)
        if hidden is None or hidden.type != "tensor(float)" or len(hidden.shape) != 3 or hidden.shape[-1] != DIMENSIONS:
            raise ValueError("invalid output metadata")
        return names

    def embed(self, text, purpose):
        text = normalize(text)
        if purpose not in PREFIX:
            raise ValueError("invalid purpose")
        # Callers send unprefixed strings. Strip an existing E5 prefix to apply the selected one once.
        while text.startswith(tuple(PREFIX.values())):
            text = text.split(" ", 1)[1]
        text = normalize(text)
        encoded = self.tokenizer.encode(PREFIX[purpose] + text, add_special_tokens=True)
        tensors = {"input_ids": encoded.ids, "attention_mask": encoded.attention_mask,
                   "token_type_ids": encoded.type_ids}
        inputs = {name: np.asarray([tensors[name]], dtype=np.int64) for name in self.inputs}
        count = len(encoded.ids)
        if not 0 < count <= MAX_TOKENS or not any(encoded.special_tokens_mask):
            raise ValueError("invalid tokenizer output")
        hidden, = self.session.run(["last_hidden_state"], inputs)
        vector = pool(hidden, inputs["attention_mask"])
        return {"identity": self.identity, "purpose": purpose, "tokenCount": count,
                "truncated": bool(encoded.overflowing), "vector": vector}
