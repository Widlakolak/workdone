"""Pomiar jakości i zasobów wewnątrz kontenera bez dostępu do sieci."""

import argparse
import http.client
import json
import math
from pathlib import Path
import platform
import socket
import statistics
import time

MODEL_ID = "multilingual-e5-small-int8-v1"
LABELS = ("relevant", "related", "unrelated")


def request(path, text=None):
    connection = http.client.HTTPConnection("127.0.0.1", 8090, timeout=21)
    try:
        body = None if text is None else json.dumps({"input": text, "purpose": "QUERY", "modelId": MODEL_ID})
        connection.request("GET" if text is None else "POST", path, body, {"Content-Type": "application/json"})
        response = connection.getresponse()
        raw = response.read(32769)
        if len(raw) > 32768:
            raise ValueError("oversized response")
        return response.status, json.loads(raw)
    finally:
        connection.close()


def percentile(numbers, fraction):
    return sorted(numbers)[max(0, math.ceil(len(numbers) * fraction) - 1)] if numbers else None


def distribution(numbers):
    return {"count": len(numbers), "p05": percentile(numbers, 0.05), "median": statistics.median(numbers) if numbers else None,
            "p95": percentile(numbers, 0.95)}


def quality(cases, values):
    def group(selected):
        metrics, relevant, unrelated, related, hard_rank1 = [], [], [], [], []
        for case in selected:
            items = [(text, label) for label in LABELS for text in case[label]]
            scored = list(zip(items, values[case["id"]], strict=True))
            ordered = sorted(scored, key=lambda row: (-row[1], row[0][0].casefold(), row[0][0]))
            ranks = [rank for rank, (item, _) in enumerate(ordered, 1) if item[1] == "relevant"]
            positive = [score for item, score in scored if item[1] == "relevant"]
            negative = [score for item, score in scored if item[1] != "relevant"]

            def accuracy(a, b):
                return 1.0 if a > b else 0.5 if a == b else 0.0

            metrics.append((sum(i <= 1 for i in ranks) / len(ranks), sum(i <= 3 for i in ranks) / len(ranks),
                            1 / min(ranks), statistics.mean(accuracy(a, b) for a in positive for b in negative)))
            relevant.extend(positive)
            unrelated.extend(score for item, score in scored if item[1] == "unrelated")
            related.extend(score for item, score in scored if item[1] == "related")
            if case["hardNegative"]:
                hard_rank1.append(ordered[0][0][1] == "related")
        scores = dict(zip(("recallAt1", "recallAt3", "mrr", "pairwiseAccuracy"),
                          (statistics.mean(column) for column in zip(*metrics)), strict=True))
        return {"cases": len(selected), **scores, "relevantCosine": distribution(relevant),
                "relatedCosine": distribution(related), "unrelatedCosine": distribution(unrelated),
                "relatedAtRank1": sum(hard_rank1)}

    return {"overall": group(cases), "bilingual": group([case for case in cases if case["bilingual"]]),
            "hardNegatives": group([case for case in cases if case["hardNegative"]])}


def cgroup_value(*paths):
    for path in paths:
        try:
            return int(Path("/sys/fs/cgroup", path).read_text().strip())
        except (OSError, ValueError):
            continue
    return None


def cpu_seconds():
    try:
        values = dict(line.split() for line in Path("/sys/fs/cgroup/cpu.stat").read_text().splitlines())
        return int(values["usage_usec"]) / 1e6
    except (OSError, KeyError, ValueError):
        nanos = cgroup_value("cpuacct/cpuacct.usage", "cpu,cpuacct/cpuacct.usage")
        return None if nanos is None else nanos / 1e9


class Measurements:
    def __init__(self):
        self.failed = self.timeouts = 0
        self.tokens = []
        self.truncated = 0
        self.identity = None

    def embed(self, text):
        started = time.monotonic()
        try:
            status, result = request("/v1/embeddings", text)
            if status != 200 or result["identity"] != self.identity or result["purpose"] != "QUERY":
                raise ValueError("invalid inference")
            vector = result["vector"]
            if (len(vector) != 384 or not all(math.isfinite(value) for value in vector)
                    or abs(math.hypot(*vector) - 1) > 0.001):
                raise ValueError("invalid vector")
            self.tokens.append(result["tokenCount"])
            self.truncated += result["truncated"]
            return vector, time.monotonic() - started
        except (socket.timeout, TimeoutError):
            self.timeouts += 1
        except (OSError, ValueError, KeyError, http.client.HTTPException):
            self.failed += 1
        return None, None


def resources():
    status = {}
    try:
        status = dict(line.split(":", 1) for line in Path("/proc/1/status").read_text().splitlines())
    except OSError:
        pass
    peak_rss = status.get("VmHWM", "").split()
    return {
        "architecture": platform.machine(),
        "cpuFlags": next((line.split(":", 1)[1].split() for line in Path("/proc/cpuinfo").read_text().splitlines()
                          if line.startswith(("flags", "Features"))), []),
        "modelBytes": sum(file.stat().st_size for file in Path("/model").rglob("*") if file.is_file()),
        "workerPeakRssKiB": int(peak_rss[0]) if peak_rss else None,
        "containerMemoryCurrentBytes": cgroup_value("memory.current", "memory/memory.usage_in_bytes"),
        "containerMemoryPeakBytes": cgroup_value("memory.peak", "memory/memory.max_usage_in_bytes"),
        "containerMemoryLimitBytes": cgroup_value("memory.max", "memory/memory.limit_in_bytes"),
        "containerCpuSeconds": cpu_seconds(),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--started-at", type=float)
    args = parser.parse_args()
    cases = json.loads(args.corpus.read_text())["cases"]
    if args.started_at is None:
        print(json.dumps({"localHash": quality(cases, json.loads(args.baseline.read_text()))}, indent=2))
        return 0
    data = Measurements()
    first = None
    warm = []
    cache = {}
    hits = misses = 0
    scores = {}
    state = "UNAVAILABLE"
    cold = None
    cycle = None
    while time.time() - args.started_at < 90:
        try:
            status, result = request("/health/ready")
            state = result.get("state", "UNAVAILABLE")
            if status == 200 and result["identity"]["modelId"] == MODEL_ID:
                cold = time.time() - args.started_at
                data.identity = result["identity"]
                break
            if state != "INITIALIZING":
                break
        except (OSError, http.client.HTTPException):
            pass
        time.sleep(0.1)
    if cold is not None:
        _, first = data.embed("Tworzenie aplikacji i integracji serwerowych")
        # Każde żądanie przechodzi przez ONNX. Dłuższy tekst sprawdza górny limit tokenów.
        inputs = ("Obsługa usterek aplikacji oraz odtwarzanie zgłoszeń użytkowników",
                  "Design a service that reconciles transactions and produces a report",
                  "Automatyczne przetwarzanie zamówień po stronie serwera. " * 35)
        for index in range(30):
            _, latency = data.embed(inputs[index % len(inputs)])
            if latency is not None:
                warm.append(latency)
            elif data.failed + data.timeouts >= 3:
                break
        cycle_start = time.monotonic()
        cycle_successes = 0
        for index in range(8):
            if time.monotonic() - cycle_start > 70:
                break
            result, _ = data.embed(inputs[index % len(inputs)])
            if result is None:
                break
            cycle_successes += 1
        cycle = {"seconds": time.monotonic() - cycle_start, "successfulInferences": cycle_successes}
        quality_start = time.monotonic()
        quality_tokens, quality_truncated = len(data.tokens), data.truncated

        def vector(text):
            nonlocal hits, misses
            if text in cache:
                hits += 1
                return cache[text]
            misses += 1
            result, _ = data.embed(text)
            if result is None:
                raise ValueError("incomplete quality run")
            cache[text] = result
            return result

        try:
            for case in cases:
                query = vector(case["query"])
                scores[case["id"]] = [sum(a * b for a, b in zip(query, vector(text), strict=True))
                                      for label in LABELS for text in case[label]]
                # Powtórzenie tej samej reprezentacji sprawdza ścieżkę trafienia.
                vector(case["query"])
        except ValueError:
            pass
        quality_seconds = time.monotonic() - quality_start
        quality_results = {"completedCases": len(scores), "seconds": quality_seconds,
                           "newVectors": len(data.tokens) - quality_tokens, "truncated": data.truncated - quality_truncated}
    else:
        quality_results = {"completedCases": 0}
    report = {
        **resources(), "state": state, "identity": data.identity, "coldStartupSeconds": cold, "firstInferenceSeconds": first,
        "warmSeconds": distribution(warm), "successes": len(data.tokens), "failed": data.failed,
        "timeouts": data.timeouts, "tokenCounts": data.tokens, "truncated": data.truncated,
        "benchmarkMemoryCache": {"hits": hits, "misses": misses}, "qualityRun": quality_results, "syntheticCycle": cycle,
    }
    if len(scores) == len(cases):
        report["e5"] = quality(cases, scores)
    if args.baseline is not None:
        report["localHash"] = quality(cases, json.loads(args.baseline.read_text()))
    print(json.dumps(report, indent=2))
    return 0 if len(scores) == len(cases) and len(warm) >= 30 else 1


if __name__ == "__main__":
    raise SystemExit(main())
