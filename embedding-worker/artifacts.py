"""Przygotowanie i walidacja przypiętego zestawu plików modelu."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

MODEL_ID = "multilingual-e5-small-int8-v1"
REPRESENTATION = "e5-mean-l2-128-v1"
UPSTREAM = "intfloat/multilingual-e5-small"
CONVERSION = "Xenova/multilingual-e5-small"
REVISION = "761b726dd34fb83930e26aab4e9ac3899aa1fa78"
MODEL_FILE = "onnx/model_quantized.onnx"
MODEL_SHA = "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193"
FILES = {MODEL_FILE: 150_000_000, "tokenizer.json": 32_000_000, "config.json": 65_536}
MANIFEST = "manifest.json"
HEX = re.compile(r"[0-9a-f]{64}")
DIMENSIONS = 384
MAX_TOKENS = 128
IDENTITY = {
    "modelId": MODEL_ID,
    "representationVersion": REPRESENTATION,
    "upstreamModel": UPSTREAM,
    "conversionRepository": CONVERSION,
    "revision": REVISION,
    "modelSha256": MODEL_SHA,
    "quantization": "ONNX_INT8",
    "dimensions": DIMENSIONS,
    "pooling": "attention-mask-mean-l2",
    "maxTokens": MAX_TOKENS,
    "textNormalization": "nfc-whitespace-v1",
}


class IntegrityError(ValueError):
    pass


def strict_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate key")
        result[key] = value
    return result


def decode(raw):
    def invalid_constant(_):
        raise ValueError("invalid JSON constant")
    return json.loads(raw.decode("utf-8"), object_pairs_hook=strict_object, parse_constant=invalid_constant)


def digest(path, maximum):
    if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= maximum:
        raise IntegrityError("invalid file")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def canonical(manifest):
    return json.dumps(manifest, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def verify(directory):
    if not directory.exists():
        raise FileNotFoundError("missing model")
    if directory.is_symlink() or not directory.is_dir():
        raise IntegrityError("invalid model directory")
    try:
        # Model does not use external ONNX data. Reject additional files, links and directories.
        expected = {*FILES, "onnx", MANIFEST}
        actual = {path.relative_to(directory).as_posix() for path in directory.rglob("*")}
        if actual != expected or (directory / "onnx").is_symlink():
            raise IntegrityError("unexpected file set")
        manifest_path = directory / MANIFEST
        digest(manifest_path, 8192)
        manifest = decode(manifest_path.read_bytes())
        if set(manifest) != {"identity", "files"} or manifest["identity"] != IDENTITY:
            raise IntegrityError("invalid identity")
        files = manifest["files"]
        if set(files) != set(FILES) or files[MODEL_FILE] != MODEL_SHA:
            raise IntegrityError("invalid hashes")
        for name, maximum in FILES.items():
            if not isinstance(files[name], str) or not HEX.fullmatch(files[name]):
                raise IntegrityError("invalid checksum")
            if digest(directory / name, maximum) != files[name]:
                raise IntegrityError("checksum mismatch")
        if decode((directory / "config.json").read_bytes()).get("hidden_size") != DIMENSIONS:
            raise IntegrityError("invalid hidden size")
        return {
            **IDENTITY,
            "manifestSha256": hashlib.sha256(canonical(manifest)).hexdigest(),
            "tokenizerSha256": files["tokenizer.json"],
        }
    except (OSError, ValueError, TypeError, AttributeError) as error:
        raise IntegrityError("model integrity verification failed") from error


def prepare(directory):
    if directory.exists():
        return verify(directory)
    with tempfile.TemporaryDirectory(prefix=".e5-", dir=directory.parent) as temp:
        staging = Path(temp) / "model"
        (staging / "onnx").mkdir(parents=True)
        for name, maximum in FILES.items():
            subprocess.run([
                "curl", "--fail", "--silent", "--show-error", "--location", "--max-redirs", "5",
                "--proto", "=https", "--proto-redir", "=https", "--connect-timeout", "10",
                "--max-time", "300", "--max-filesize", str(maximum), "--output", str(staging / name),
                f"https://huggingface.co/{CONVERSION}/resolve/{REVISION}/{name}",
            ], check=True)
        manifest = {"identity": IDENTITY, "files": {
            name: digest(staging / name, maximum) for name, maximum in FILES.items()
        }}
        (staging / MANIFEST).write_bytes(canonical(manifest) + b"\n")
        identity = verify(staging)
        for name in (*FILES, MANIFEST):
            (staging / name).chmod(0o644)
        os.rename(staging, directory)
        return identity


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("operation", choices=("prepare", "verify"))
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    try:
        identity = (prepare if args.operation == "prepare" else verify)(args.directory)
    except (OSError, IntegrityError, subprocess.CalledProcessError):
        parser.exit(1, "Nie udało się przygotować lub zweryfikować modelu.\n")
    print(json.dumps(identity, sort_keys=True))


if __name__ == "__main__":
    main()
