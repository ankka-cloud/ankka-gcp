"""What the sweep removes, from what `gcloud` listed: one line each, `<what> <tab> <name> ...`.

Reads the listings in the directory given, and refuses, selecting nothing, when the project is not
marked as one that nightly runs are made in. A thing is selected only by a mark of its own.
"""

import datetime
import json
import pathlib
import sys

LABEL = "ankka-nightly"


def main(listings: pathlib.Path, now: datetime.datetime) -> int:
    def read(name: str):
        return json.loads((listings / f"{name}.json").read_text() or "[]")

    if read("project").get("labels", {}).get(LABEL) != "true":
        print(f"the project is not labelled {LABEL}=true: nothing is swept", file=sys.stderr)
        return 1

    def line(*parts: str) -> None:
        print("\t".join(parts))

    for c in read("clusters"):
        if LABEL in c.get("resourceLabels", {}):
            line("cluster", c["name"], c["location"])
    for b in read("buckets"):
        if b.get("labels", {}).get("ankka-managed-by") == "ankka-gcp":
            line("bucket", b["name"])
    made = {
        a["email"]
        for a in read("accounts")
        if a["email"].startswith("ak-") and a.get("description", "").startswith("ankka-gcp ")
    }
    # Its credentials before the account: a deleted account's may go on working for minutes.
    for k in read("keys"):
        if k["serviceAccountEmail"] in made and k["state"] != "DELETED":
            line("key", k["accessId"], k["state"])

    def gone(member: str) -> bool:
        return member.startswith("deleted:serviceAccount:ak-") or (
            member.startswith("serviceAccount:") and member.removeprefix("serviceAccount:") in made
        )

    for policy in ("project", "key"):
        if any(gone(m) for b in read(f"{policy}-policy").get("bindings", []) for m in b["members"]):
            line("members", policy)
    for email in sorted(made):
        line("account", email)
    for s in read("secrets"):
        if LABEL in s.get("labels", {}):
            line("secret", s["name"].rsplit("/", 1)[-1])
    for i in read("images"):
        age = now - datetime.datetime.fromisoformat(i["createTime"].replace("Z", "+00:00"))
        if age > datetime.timedelta(days=7):
            line("image", f"{i['package']}@{i['version']}")

    for policy in ("project", "key"):
        held = read(f"{policy}-policy")
        bindings = [
            {**b, "members": [m for m in b["members"] if not gone(m)]} for b in held.get("bindings", [])
        ]
        held["bindings"] = [b for b in bindings if b["members"]]
        (listings / f"{policy}-policy.swept.json").write_text(json.dumps(held))
    return 0


if __name__ == "__main__":
    at = sys.argv[2] if len(sys.argv) > 2 else datetime.datetime.now(datetime.timezone.utc).isoformat()
    sys.exit(main(pathlib.Path(sys.argv[1]), datetime.datetime.fromisoformat(at.replace("Z", "+00:00"))))
