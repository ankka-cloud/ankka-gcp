"""Hold every workflow to what the repository promises of them.

- No stored credential: a workflow reads no secret but GITHUB_TOKEN, and names no key file. The
  nightly run reads seven more, by name, that say which project it works in and open nothing: they
  are secrets only so that GitHub keeps them out of a public log.
- Nothing a pull request or a push runs may sign in to Google Cloud or ask for an identity token.
- A release is published by a `v*` tag and by nothing else.
- The nightly run is started by its schedule or by a person, and removes its cluster whatever
  happened.

Usage: python3 .github/workflows-check.py [directory]   (default: .github/workflows)
Needs PyYAML, which the runner's Python has; `uv run --with pyyaml` otherwise.
"""

import pathlib
import re
import sys

import yaml

SIGNS_IN = re.compile(r"google-github-actions/auth|id-token:\s*write|gcloud\s+auth")
KEY_FILE = re.compile(r"credentials_json|GOOGLE_APPLICATION_CREDENTIALS|service-account.*\.json|private_key")
PUBLISHES = re.compile(r"packages:\s*write|ghcr\.io|Docker/publish\b|gh\s+release\s+create")

NAMES = {
    "NIGHTLY_ACCOUNT",
    "NIGHTLY_ACCOUNT_NUMBER",
    "NIGHTLY_WORKLOAD_IDENTITY_PROVIDER",
    "NIGHTLY_WORKFLOW_IDENTITY",
    "NIGHTLY_PROVIDER_IDENTITY",
    "NIGHTLY_REGISTRY",
    "NIGHTLY_KMS_KEY",
}


def triggers(workflow: dict) -> dict:
    # YAML 1.1 reads the key `on` as true.
    on = workflow.get("on", workflow.get(True))
    if isinstance(on, str):
        return {on: None}
    if isinstance(on, list):
        return dict.fromkeys(on)
    return on or {}


def code(text: str) -> str:
    return "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))


def problems(path: pathlib.Path) -> list[str]:
    text = code(path.read_text())
    workflow = yaml.safe_load(text)
    on = triggers(workflow)
    found = []
    admitted = {"GITHUB_TOKEN"} | (NAMES if path.name == "nightly.yml" else set())
    for name in sorted(set(re.findall(r"secrets\.(\w+)", text)) - admitted):
        found.append(f"reads the secret {name}")
    if re.search(r"secrets\s*\[|secrets:\s*inherit", text):
        found.append("reads secrets without naming them")
    if KEY_FILE.search(text):
        found.append("names a Google key file")
    unattended = {"pull_request", "pull_request_target", "push"} & set(on)
    if SIGNS_IN.search(text) and unattended:
        found.append(f"can sign in to Google Cloud when started by {', '.join(sorted(unattended))}")
    if PUBLISHES.search(text) and on != {"push": {"tags": ["v*"]}}:
        found.append("publishes when started by something other than a v* tag")
    if path.name == "release.yml" and on != {"push": {"tags": ["v*"]}}:
        found.append("is a release started by something other than a v* tag")
    if path.name == "nightly.yml":
        if set(on) != {"schedule", "workflow_dispatch"}:
            found.append("is a nightly run started by something other than its schedule or a person")
        steps = [s for job in workflow["jobs"].values() for s in job.get("steps", [])]
        for name in sorted(n for n in NAMES if f"vars.{n}" in text):
            found.append(f"takes {name} from a variable, which a public log shows")
        down = [s for s in steps if "cluster-down.sh" in str(s.get("run", ""))]
        if not down or any(s.get("if") != "always()" for s in down):
            found.append("does not always remove its cluster")
    return [f"{path.name} {what}" for what in found]


def main(args: list[str]) -> int:
    directory = pathlib.Path(args[0] if args else ".github/workflows")
    files = sorted(directory.glob("*.y*ml"))
    if not files:
        print(f"no workflow under {directory}; has it moved?")
        return 1
    found = [p for f in files for p in problems(f)]
    print("\n".join(found) or f"{len(files)} workflow(s) hold to what the repository promises")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
