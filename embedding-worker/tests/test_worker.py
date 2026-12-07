import contextlib
from hashlib import sha256
import http.client
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from threading import Event, Thread
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np
from tokenizers import Tokenizer, models, pre_tokenizers, processors

import artifacts
from inference import Model, pool
from worker import MAX_BODY, Server


class ManifestTests(unittest.TestCase):
    def test_missing_and_corrupt_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "model"
            with self.assertRaises(FileNotFoundError):
                artifacts.verify(root)
            (root / "onnx").mkdir(parents=True)
            model = b"synthetic fixture"
            model_sha = sha256(model).hexdigest()
            files = {artifacts.MODEL_FILE: model, "config.json": b'{"hidden_size":384}', "tokenizer.json": b"{}"}
            for name, value in files.items():
                (root / name).write_bytes(value)
            with self.assertRaises(artifacts.IntegrityError):
                artifacts.verify(root)
            with patch.object(artifacts, "MODEL_SHA", model_sha), patch.dict(artifacts.IDENTITY, modelSha256=model_sha):
                manifest = {"identity": artifacts.IDENTITY,
                            "files": {name: sha256(value).hexdigest() for name, value in files.items()}}
                (root / artifacts.MANIFEST).write_bytes(artifacts.canonical(manifest))
                self.assertEqual(artifacts.verify(root)["tokenizerSha256"], manifest["files"]["tokenizer.json"])
                self.assertEqual(artifacts.prepare(root), artifacts.verify(root))
                for name, original in files.items():
                    (root / name).write_bytes(b"corrupt")
                    with self.assertRaises(artifacts.IntegrityError):
                        artifacts.verify(root)
                    (root / name).write_bytes(original)
                (root / "onnx" / "external").touch()
                with self.assertRaises(artifacts.IntegrityError):
                    artifacts.verify(root)
            with self.assertRaises(artifacts.IntegrityError):
                artifacts.verify(root)


class InferenceTests(unittest.TestCase):
    def test_attention_mask_pooling_and_errors(self):
        hidden = np.zeros((1, 3, 384), dtype=np.float32)
        hidden[0, 0, 0] = 3
        hidden[0, 1, 1] = 4
        hidden[0, 2, 2] = 99
        vector = pool(hidden, np.array([[1, 1, 0]]))
        np.testing.assert_allclose(vector[:3], [0.6, 0.8, 0])
        self.assertAlmostEqual(np.linalg.norm(vector), 1.0)
        for malformed in (np.zeros_like(hidden), hidden[:, :, :-1], hidden * np.nan, np.full_like(hidden, np.inf)):
            with self.assertRaises(ValueError):
                pool(malformed, np.array([[1, 1, 0]]))
        with self.assertRaises(ValueError):
            pool(hidden, np.array([[0, 0, 0]]))

    def test_prefix_and_truncation_with_synthetic_tokenizer(self):
        tokenizer = Tokenizer(models.WordLevel({"[UNK]": 0, "[S]": 1, "[E]": 2, "query": 3,
                                                "passage": 4, ":": 5, "Łódź": 6}, unk_token="[UNK]"))
        tokenizer.pre_tokenizer = pre_tokenizers.Whitespace()
        tokenizer.post_processor = processors.TemplateProcessing(single="[S] $A [E]", special_tokens=[("[S]", 1), ("[E]", 2)])
        tokenizer.enable_truncation(max_length=128)
        model = object.__new__(Model)
        model.tokenizer = tokenizer
        model.identity = {}
        model.inputs = {"input_ids", "attention_mask"}
        observed = []

        def inference(_, inputs):
            observed.append(inputs["input_ids"].tolist()[0])
            return [np.ones((1, inputs["attention_mask"].size, 384), dtype=np.float32)]

        model.session = SimpleNamespace(run=inference)
        q = model.embed("query: Łódź", "QUERY")
        p = model.embed("Łódź " * 200, "PASSAGE")
        self.assertEqual(observed[0], [1, 3, 5, 6, 2])
        self.assertEqual(observed[1][:4], [1, 4, 5, 6])
        self.assertEqual(observed[1][-1], 2)
        self.assertEqual(q["tokenCount"], 5)
        self.assertFalse(q["truncated"])
        self.assertEqual(p["tokenCount"], 128)
        self.assertTrue(p["truncated"])

    def test_graph_metadata_rejects_unknown_tensor(self):
        node = SimpleNamespace(name="input_ids", type="tensor(int64)", shape=["batch", "tokens"])
        mask = SimpleNamespace(name="attention_mask", type="tensor(int64)", shape=["batch", "tokens"])
        hidden = SimpleNamespace(name="last_hidden_state", type="tensor(float)", shape=["batch", "tokens", 384])
        self.assertEqual(Model.validate_graph([node, mask], [hidden]), {"input_ids", "attention_mask"})
        with self.assertRaises(ValueError):
            Model.validate_graph([node, mask, SimpleNamespace(name="unknown")], [hidden])
        with self.assertRaises(ValueError):
            Model.validate_graph([node, mask], [])

    def test_deadline_terminates_process(self):
        result = subprocess.run([sys.executable, "-c",
                                 "import time; from inference import process_deadline\n"
                                 "with process_deadline(0.05): time.sleep(2)"], timeout=4)
        self.assertEqual(result.returncode, 124)


class HttpTests(unittest.TestCase):
    def setUp(self):
        self.server = Server(("127.0.0.1", 0))
        self.serve = Thread(target=self.server.serve_forever)
        self.serve.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.serve.join, 2)
        self.addCleanup(self.server.shutdown)

    def call(self, endpoint="/v1/embeddings", body=None, raw=None):
        with contextlib.closing(http.client.HTTPConnection(*self.server.server_address, timeout=3)) as client:
            if body is None and raw is None:
                client.request("GET", endpoint)
            else:
                client.request("POST", endpoint, raw if raw is not None else json.dumps(body),
                               {"Content-Type": "application/json"})
            response = client.getresponse()
            return response.status, json.loads(response.read())

    @staticmethod
    def body(text="Próba języka polskiego"):
        return {"modelId": artifacts.MODEL_ID, "purpose": "QUERY", "input": text}

    def test_bounds_readiness_and_no_logging(self):
        captured = io.StringIO()
        with contextlib.redirect_stderr(captured):
            self.assertEqual(self.call("/health/live")[0], 200)
            self.assertEqual(self.call("/health/ready"), (503, {"state": "INITIALIZING"}))
            self.server.initialize(Path("/model-fixture-that-does-not-exist"))
            self.assertEqual(self.call("/health/ready"), (503, {"state": "MODEL_MISSING"}))
            self.assertEqual(self.call(raw=b"x" * (MAX_BODY + 1))[0], 413)
            for body in (self.body("x" * 4001), self.body("---"), self.body("query: "),
                         self.body() | {"purpose": "RETRIEVAL"}, self.body() | {"modelId": "other"}):
                self.assertEqual(self.call(body=body)[0], 400)
            self.assertEqual(self.call(raw=b'{"input":"unique-secret","input":"a"}')[0], 400)
            self.server.state = "READY"
            self.server.model = SimpleNamespace(identity={}, embed=lambda *_: {"vector": [1.0] * MAX_BODY})
            self.assertEqual(self.call("/health/ready")[0], 200)
            self.assertEqual(self.call(body=self.body())[0], 500)
        self.assertEqual(captured.getvalue(), "")

    def test_busy_and_failed_inference_quarantines_worker(self):
        entered, release = Event(), Event()

        def inference(*_):
            entered.set()
            release.wait(2)
            raise RuntimeError("synthetic transport failure")

        self.server.state = "READY"
        self.server.model = SimpleNamespace(identity={}, embed=inference)
        result = []
        first = Thread(target=lambda: result.append(self.call(body=self.body())))
        first.start()
        try:
            self.assertTrue(entered.wait(2))
            self.assertEqual(self.call(body=self.body()), (503, {"state": "BUSY"}))
        finally:
            release.set()
            first.join()
        self.assertEqual(result, [(503, {"state": "FAILED"})])
        self.assertEqual(self.call("/health/ready"), (503, {"state": "FAILED"}))


if __name__ == "__main__":
    unittest.main()
