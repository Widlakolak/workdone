#!/usr/bin/env python3
"""Make a private, unapproved review draft from the bounded WorkDone export."""
import argparse
import json
import os
from collections import Counter
from pathlib import Path
import re
import sys
import unicodedata

TARGETS = {
    "JAVA_BACKEND_FULL_STACK": 12,
    "AI_AUTOMATION_INTEGRATION": 8,
    "SUPPORT_QA_PROJECT_SUPPORT": 8,
    "FREELANCE": 8,
    "PROBLEMATIC": 4,
}
CONTACT = re.compile(
    r"(?i)\b(?:https?://|www\.)[^\s<>\x22]+|[\w.%+\-]+@[\w.\-]+\.[a-z]{2,}\b"
)
PHONE = re.compile(r"(?i)\b(?:phone|telefon|tel\.?)[ \t]*:[ \t]*\+?\d[\d ()-]{5,}\d")


def redact(value):
    if isinstance(value, str):
        return PHONE.sub("[contact removed]", CONTACT.sub("[contact removed]", value))
    if isinstance(value, list):
        return [redact(item) for item in value]
    if isinstance(value, dict):
        return {key: redact(item) for key, item in value.items()}
    return value


def content_key(offer):
    return tuple(" ".join(unicodedata.normalize("NFKC", offer.get(key) or "").lower().split())
                 for key in ("title", "description", "location"))


def prepare(rows):
    selected, reserve = [], []
    counts = Counter()
    seen_sources, seen_content = set(), set()
    for row in sorted(rows, key=lambda row: (row["stratum"], row["sampling"]["rank"], row["sourceId"])):
        stratum = row["stratum"]
        offer = row["offer"].copy()
        metadata = offer.get("sourceMetadata")
        if metadata:
            employer = metadata.get("employerPosting")
            if employer:
                metadata["employerPosting"] = {key: value for key, value in employer.items()
                                              if key not in {"boardKey", "identityNamespace", "team", "departments"}}
            project = (metadata.get("opportunity") or {}).get("project")
            if project:
                project.pop("statusId", None)
        offer = redact(offer)
        key = content_key(offer)
        if row["sourceId"] in seen_sources or key in seen_content or not key[0]:
            continue
        seen_sources.add(row["sourceId"])
        seen_content.add(key)
        entry = {
            "id": f"obs-{len(seen_content):04d}",
            "language": None,
            "stratum": stratum,
            "completeness": None,
            "acquisition": "STORED",
            "historicalQueryRefs": None,
            "duplicateGroup": None,
            "labels": {"eligibility": None, "usefulness": None, "reason": None},
            "offer": offer,
        }
        if counts[stratum] < TARGETS[stratum]:
            selected.append(entry)
            counts[stratum] += 1
        else:
            reserve.append(entry)
    return selected, reserve, counts


def external(path, checkout, *, existing=False):
    resolved = path.resolve(strict=existing)
    if resolved.is_relative_to(checkout):
        raise ValueError("use a private directory outside the checkout")
    return resolved


def write_draft(path, entries):
    with open(path, "x", encoding="utf-8", opener=create_private) as stream:
        json.dump({"schema": "real-matching-observations-v1", "approvedAnonymized": False,
                   "approvedLabels": False, "entries": entries}, stream, ensure_ascii=False, indent=2)
        stream.write("\n")


def create_private(path, flags):
    return os.open(path, flags, 0o600)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    parser.add_argument("draft", type=Path)
    parser.add_argument("reserve", type=Path)
    args = parser.parse_args()
    checkout = Path(__file__).resolve().parents[2]
    try:
        raw = external(args.export, checkout, existing=True)
        draft = external(args.draft, checkout)
        reserve = external(args.reserve, checkout)
        if draft == reserve or draft.exists() or reserve.exists() or raw.stat().st_size > 32 * 1024 * 1024:
            raise ValueError("invalid input/output paths or oversized export")
        with raw.open(encoding="utf-8") as stream:
            rows = [json.loads(line) for line in stream if line.strip()]
        if not rows or len(rows) > 80:
            raise ValueError("invalid export size")
        selected, rest, counts = prepare(rows)
        write_draft(draft, selected)
        write_draft(reserve, rest)
    except (OSError, ValueError, KeyError, TypeError):
        sys.exit("SAMPLE_PREPARATION_FAILED")
    for stratum, target in TARGETS.items():
        print(f"{stratum} {counts[stratum]}/{target}")
    print(f"RESERVE {len(rest)}")


if __name__ == "__main__":
    main()
