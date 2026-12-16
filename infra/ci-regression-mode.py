#!/usr/bin/env python3
import json
import os
import re
import subprocess
import sys
from pathlib import Path


BACKEND_PACKAGE = "backend/src/main/java/com/workdone/backend/"
PREVIEW_PACKAGE = "backend/src/test/java/com/workdone/backend/joboffer/matching"
STANDARD_DOCS = {"ReadME.md", "infra/DEPLOYMENT.md", "infra/PERSISTENCE.md", "infra/EMAIL-INGESTION.md"}
ORDINARY_CODE = (
    "joboffer/ingestion/", "joboffer/analysis/", "security/", "ai/model/", "ai/embedding/",
)
PERSISTENCE_FILES = {"ConfigController.java", "DynamicConfigService.java", "OfferEmbeddingService.java"}
PERSISTENCE_NAMES = re.compile(r"(Jdbc|Repository|Store|Entity|Persistence|Migration|Transaction|Postgres|Flyway)")


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL)


def commit(value):
    if not isinstance(value, str) or not re.fullmatch(r"[a-f0-9]{40}", value) or value == "0" * 40:
        raise ValueError("Invalid commit")
    return value


def requires_full(path):
    if path in STANDARD_DOCS or path.startswith("docs/"):
        return False
    directory, _, name = path.rpartition("/")
    if directory == PREVIEW_PACKAGE and name.startswith("GmailLeadPreview") and name.endswith(".java"):
        return False
    if path.startswith("backend/src/test/java/"):
        return bool(PERSISTENCE_NAMES.search(name))
    if path.startswith(BACKEND_PACKAGE):
        relative = path.removeprefix(BACKEND_PACKAGE)
        if relative.startswith(ORDINARY_CODE):
            return name in PERSISTENCE_FILES or bool(PERSISTENCE_NAMES.search(name))
    # Infrastructure, migrations, dependencies, storage and unfamiliar paths get full coverage.
    return True


def select_mode(event_name, event, head):
    if event_name not in {"pull_request", "push"}:
        return "full"
    head = commit(head)
    if git("rev-parse", "HEAD").decode().strip() != head:
        return "full"
    if event_name == "pull_request":
        pull = event["pull_request"]
        base = commit(pull["base"]["sha"])
        parents = git("show", "-s", "--format=%P", head).decode().split()
        if parents != [base, commit(pull["head"]["sha"])]:
            return "full"
    else:
        if event["ref"] != "refs/heads/main" or commit(event["after"]) != head:
            return "full"
        base = commit(event["before"])
        git("merge-base", "--is-ancestor", base, head)

    # Treat a rename as deletion plus addition so both paths affect selection.
    changes = git("diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", base, head, "--")
    if not changes or not changes.endswith(b"\0"):
        return "full"
    paths = map(os.fsdecode, changes[:-1].split(b"\0"))
    return "full" if any(map(requires_full, paths)) else "standard"


def postgres_versions(event_name, event):
    if event_name != "workflow_dispatch":
        return ["15.4"]
    selected = event.get("inputs", {}).get("postgres", "15.4")
    if selected == "both":
        return ["15.4", "17"]
    if selected == "17-legacy-cache":
        return ["17"]
    if selected in {"15.4", "17"}:
        return [selected]
    raise ValueError("Invalid PostgreSQL selection")


def main(event_name, event_file, head):
    try:
        event = json.loads(Path(event_file).read_bytes())
        return select_mode(event_name, event, head)
    except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError):
        print("Changed files could not be verified. Using full regression.", file=sys.stderr)
        return "full"


if __name__ == "__main__":
    if sys.argv[1] == "--postgres":
        event_name, event_file = sys.argv[2:]
        event = json.loads(Path(event_file).read_bytes())
        print(json.dumps(postgres_versions(event_name, event)))
    else:
        print(main(*sys.argv[1:]))
