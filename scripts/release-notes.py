#!/usr/bin/env python3
"""Generate publication notes from verified source-bound release evidence."""
import hashlib
import json
from pathlib import Path

root = Path("verification-runs/release")
readiness = json.loads((root / "readiness.json").read_text())
maven = json.loads((root / "maven/summary.json").read_text())
package = json.loads((root / "package/package-verification.json").read_text())
assert readiness["status"] == maven["status"] == package["status"] == "PASS"
assert readiness["publicationSource"] == maven["sourceCommit"] == package["sourceCommit"]
assert len(readiness["gates"]) == 7 and all(g["conclusion"] == "success" for g in readiness["gates"])
assets = root / "assets"
jar = assets / "causalqa-1.0.1.jar"
archive = assets / "CausalQA-portable.zip"
assert hashlib.sha256(jar.read_bytes()).hexdigest() == maven["jarSha256"] == package["jarSha256"]
assert hashlib.sha256(archive.read_bytes()).hexdigest() == package["archiveSha256"]
tests = maven["tests"]
assert tests["tests"] >= 400 and all(tests[k] == 0 for k in ("failures", "errors", "skipped"))
core = maven["algorithmicCore"]
whole = maven["wholeApplication"]
notes = Path("docs/release-1.0.1.md").read_text(encoding="utf-8")
notes += "\n## Verified publication results\n\n"
notes += f"- Source: `{readiness['publicationSource']}`; accepted pull request #{readiness['acceptedPullRequest']}.\n"
notes += f"- Unique Maven tests: **{tests['tests']}**; zero failures, errors or skips.\n"
notes += f"- Algorithmic core: **{core['LINE']['percent']}% line / {core['BRANCH']['percent']}% branch** coverage across the eight declared modules.\n"
notes += f"- Whole application in the Maven JUnit JVM: **{whole['LINE']['percent']}% line / {whole['BRANCH']['percent']}% branch** coverage. Child fixture processes and separate native runs are outside this coverage scope.\n"
notes += f"- Clean portable installation: **{len(package['checks'])} checks passed**.\n\n"
notes += "\n".join(f"- [{g['name']}]({g['url']}): success" for g in readiness["gates"]) + "\n"
(root / "release-notes.md").write_text(notes, encoding="utf-8", newline="\n")
print("Source-bound release notes generated")
