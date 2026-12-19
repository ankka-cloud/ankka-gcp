"""Every scenario of the two suites, from the reports sbt writes: passed, failed or not run, and why.

    python3 scripts/nightly/report.py <directory to write to> <title>=<directory to look in> ...

A file named there instead of a directory is a log, whose `measured: ` lines are listed. Prints a Markdown summary, and writes the reports there with the test account's names taken out: what
a run of a public repository uploads, anyone can read.
"""

import os
import pathlib
import re
import sys
import xml.etree.ElementTree as tree

SUITES = re.compile(r"TEST-.*\.(CloudProviderClusterFeatures|FulfilmentCloudFeatures|InstallFeatures)\.xml$")


def redacted(text: str) -> str:
    names = {
        k: v for k, v in os.environ.items()
        if k.startswith("NIGHTLY_") and k not in ("NIGHTLY_LOCATION", "NIGHTLY_ZONE") and v
    }
    # The longest first: the account's id is part of most of the others.
    for name, value in sorted(names.items(), key=lambda kv: -len(kv[1])):
        text = text.replace(value, f"({name})")
    return text


def main(out: pathlib.Path, wanted: list[str]) -> int:
    out.mkdir(parents=True, exist_ok=True)
    for pair in wanted:
        title, where = pair.split("=", 1)
        print(f"## {title}\n")
        if pathlib.Path(where).is_file():
            lines = redacted(pathlib.Path(where).read_text(errors="replace")).splitlines()
            print("".join(f"- {l.split('measured: ')[1]}\n" for l in lines if "measured: " in l))
            continue
        reports = [p for p in pathlib.Path(where).rglob("TEST-*.xml") if SUITES.search(p.name)]
        if not reports:
            print("It did not run.\n")
            continue
        states: dict[str, list[str]] = {"failed": [], "not run": [], "passed": []}
        for report in reports:
            text = redacted(report.read_text())
            (out / report.name).write_text(text)
            root = tree.fromstring(text)
            for case in root.iter("testcase"):
                failed = case.find("failure") is not None or case.find("error") is not None
                state = "failed" if failed else "not run" if case.find("skipped") is not None else "passed"
                # A suite that was ignored whole is one case with no name.
                states[state].append(case.get("name") or f"every scenario of {report.name}")
        for state, names in states.items():
            print(f"**{len(names)} {state}**\n")
            print("".join(f"- {n}\n" for n in names))
    return 0


if __name__ == "__main__":
    sys.exit(main(pathlib.Path(sys.argv[1]), sys.argv[2:]))
