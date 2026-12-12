#!/usr/bin/env python3
"""Build a source-bound portable CausalQA distribution and test a clean extraction.

This is a distribution gate, not a declaration that all original product
requirements are complete. No repository changes or external service calls.
"""
from pathlib import Path, PurePosixPath
import argparse, hashlib, json, os, re, shutil, socket, stat, subprocess, sys
import tempfile, time, urllib.request, zipfile

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "causalqa-cli/target/causalqa-cli-1.0.1.jar"
REQUIRED_CLASSES = {
    "org/springframework/boot/SpringApplication.class",
    "org/sqlite/JDBC.class",
    "io/causalqa/server/nativeapi/SpringRuntime.class",
    "io/causalqa/observation/nativeapi/NativeWorkflowTransport.class",
    "META-INF/services/io.causalqa.observation.WorkflowTransport",
    "META-INF/services/io.causalqa.server.HttpRuntimeFactory",
    "io/causalqa/cli/Main.class",
    "io/causalqa/observation/nativeapi/NativeOrderFlowTransport.class",
    "io/causalqa/observation/LiveOrderFlowJourney.class",
    "org/postgresql/Driver.class",
    "org/apache/kafka/clients/consumer/KafkaConsumer.class",
    "io/grpc/ManagedChannel.class",
    "META-INF/services/io.causalqa.observation.NativeTransport",
    "web/index.html", "web/app.js", "web/styles.css", "web/quickstart.html", "web/quickstart-ru.html"
}
LAUNCHERS = ("causalqa.cmd", "causalqa.sh", "Start-CausalQA.ps1", "start.sh")

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def write(path, obj):
    path.write_text(json.dumps(obj, indent=2, sort_keys=True, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")

def call(args, cwd=ROOT, timeout=120, expected=0, env=None):
    cmd = [str(x) for x in args]
    proc = subprocess.run(cmd, cwd=cwd, env=env, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=timeout)
    if proc.returncode != expected:
        raise RuntimeError(f"{Path(cmd[0]).name} exit {proc.returncode}, expected {expected}\n{proc.stdout[-1600:]}\n{proc.stderr[-1600:]}")
    return proc.stdout.strip()

def java():
    name = "java.exe" if os.name == "nt" else "java"
    p = Path(os.environ["JAVA_HOME"]) / "bin" / name if "JAVA_HOME" in os.environ else shutil.which(name)
    if p is None or not Path(p).is_file():
        raise RuntimeError("Java 21 is required")
    return str(p)

def revision():
    value = call(["git", "rev-parse", "HEAD"])
    if not re.fullmatch(r"[a-f0-9]{40}", value) or call(["git", "status", "--porcelain", "--untracked-files=normal"]):
        raise RuntimeError("Distribution must be built from a clean Git revision")
    if os.environ.get("GITHUB_SHA") and value != os.environ["GITHUB_SHA"]:
        raise RuntimeError("Source revision mismatch")
    return value

def put_file(z, source, name, executable=False):
    if not source.is_file() or source.is_symlink():
        raise RuntimeError("Missing or unexpected distribution input: " + name)
    info = zipfile.ZipInfo(name, (2020,1,1,0,0,0))
    info.create_system = 3
    info.external_attr = ((stat.S_IFREG | (0o755 if executable else 0o644)) << 16)
    z.writestr(info, source.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)

def pack(out, commit, jar):
    with zipfile.ZipFile(jar) as j:
        if j.testzip() is not None or not REQUIRED_CLASSES <= set(j.namelist()):
            raise RuntimeError("Expected complete dependency-resolved Maven JAR")
    stage = out / "package"
    stage.mkdir()
    shutil.copyfile(jar, stage / "causalqa.jar")
    for name in (*LAUNCHERS, "LICENSE", "CHANGELOG.md", "SECURITY.md"):
        shutil.copyfile(ROOT / name, stage / name)
    for name in ("README.md", "README_RU.md"):
        shutil.copyfile(ROOT / "docs" / ("portable-" + name), stage / name)
    shutil.copytree(ROOT / "infrastructure",stage / "infrastructure")
    shutil.copyfile(ROOT / "compose.yaml",stage / "compose.yaml")
    (stage / "docs").mkdir()
    for name in ("guide.md","workflows.md","acceptance.md","release-1.0.0.md","release-1.0.1.md","quickstart.md","quickstart_RU.md","verification-1.0.0.md","verification-1.0.1.md"):
        shutil.copyfile(ROOT / "docs" / name, stage / "docs" / name)
    (stage / "docs/images").mkdir()
    shutil.copyfile(ROOT / "docs/images/browser-summary.json", stage / "docs/images/browser-summary.json")
    shutil.copytree(ROOT / "examples", stage / "examples")
    files = sorted(p for p in stage.rglob("*") if p.is_file())
    manifest = {"schemaVersion": 1, "sourceCommit": commit, "distribution": "native-java21",
                "files": {p.relative_to(stage).as_posix(): sha(p) for p in files}}
    write(stage / "distribution.json", manifest)
    archive = out / "CausalQA-portable.zip"
    with zipfile.ZipFile(archive, "x") as z:
        for p in sorted(stage.rglob("*")):
            if p.is_file():
                name = p.relative_to(stage).as_posix()
                put_file(z, p, name, name in ("causalqa.sh", "start.sh"))
    shutil.rmtree(stage)
    return archive

def extract(archive, dest, commit):
    dest.mkdir()
    with zipfile.ZipFile(archive) as z:
        infos = z.infolist()
        if z.testzip() is not None or len(infos) != len({i.filename for i in infos}):
            raise RuntimeError("Invalid archive")
        if sum(i.file_size for i in infos) > 160 * 1024 * 1024:
            raise RuntimeError("Unexpected archive size")
        for i in infos:
            p = PurePosixPath(i.filename)
            if p.is_absolute() or ".." in p.parts or "\\" in i.filename or i.is_dir():
                raise RuntimeError("Unexpected archive entry")
            target = dest.joinpath(*p.parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("xb") as f:
                f.write(z.read(i))
            if os.name != "nt":
                target.chmod(0o755 if i.filename in ("causalqa.sh", "start.sh") else 0o644)
    m = json.loads((dest / "distribution.json").read_text(encoding="utf-8"))
    actual = {p.relative_to(dest).as_posix(): sha(p) for p in dest.rglob("*") if p.is_file() and p.name != "distribution.json"}
    if m["sourceCommit"] != commit or m["files"] != actual:
        raise RuntimeError("Extracted distribution does not match manifest")
    return m

def cli(root, *args, expected=0, timeout=120, launcher=False):
    if launcher:
        cmd = ["cmd.exe", "/d", "/c", "causalqa.cmd"] if os.name == "nt" else ["./causalqa.sh"]
    else:
        cmd = [java(), "-Xmx384m", "-jar", "causalqa.jar"]
    return call([*cmd, *args], cwd=root, expected=expected, timeout=timeout)

def check_manifest(bundle, expected):
    m = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
    for name, digest in m["files"].items():
        if sha(bundle / name) != digest:
            raise RuntimeError("Report checksum mismatch: " + name)
    c = json.loads((bundle / "comparison.json").read_text(encoding="utf-8"))
    allowed = {"PASS", "EXPECTED_CHANGE"} if expected == "PASS" else {"REGRESSION"}
    if c["status"] not in allowed or c["complete"] is not True:
        raise RuntimeError(f"Unexpected comparison status: {c['status']} (expected {expected})")
    if expected == "PASS" and (c["signatures"] or any(x["verdict"]!="PASS" for x in c["baselineChecks"]+c["candidateChecks"])):
        raise RuntimeError("Permitted comparison has an unsatisfied business oracle")
    if c["releaseAllowed"] != (expected == "PASS"):
        raise RuntimeError("Incorrect release decision")
    return c

def browser_server(root, checks):
    # Port zero: the application itself owns the assigned loopback listener.
    log = root / "server-output.txt"
    with log.open("wb") as stream:
        process = subprocess.Popen([java(), "-Xmx256m", "-jar", "causalqa.jar", "serve", "--port", "0", "--store", "smoke-runs"],
                                   cwd=root, stdout=stream, stderr=subprocess.STDOUT)
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                if process.poll() is not None:
                    raise RuntimeError("Packaged web server exited")
                text = log.read_text(encoding="utf-8", errors="replace")
                found = re.search(r"CausalQA: (http://127\.0\.0\.1:\d+)", text)
                if found:
                    origin = found.group(1)
                    break
                time.sleep(.15)
            else:
                raise RuntimeError("Packaged web server readiness deadline")
            for path, ctype in (("/", "text/html"), ("/quickstart", "text/html"), ("/quickstart/ru", "text/html"), ("/app.js", "text/javascript"), ("/styles.css", "text/css"), ("/api/metadata", "application/json"), ("/api/history", "application/json")):
                with opener.open(origin + path, timeout=8) as response:
                    body = response.read(2*1024*1024)
                    if response.status != 200 or not body or not response.headers["Content-Type"].startswith(ctype):
                        raise RuntimeError("Packaged UI resource unavailable: " + path)
                    if path == "/api/history":
                        history = json.loads(body)["runs"]
                        if len(history) < 2:
                            raise RuntimeError("Packaged UI cannot read comparison history")
                checks.append("packaged-web-" + (path.strip("/").replace("/", "-") or "home"))
        finally:
            process.terminate()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)

def smoke(archive, commit, out):
    checks = []
    with tempfile.TemporaryDirectory(prefix="causalqa clean installation ") as temporary:
        root = Path(temporary) / "CausalQA package \u0442\u0435\u0441\u0442"
        m = extract(archive, root, commit)
        checks.append("clean-extraction-file-digests")
        checks.append("installation-path-with-spaces-and-unicode")
        if "CausalQA" not in cli(root, "--help", launcher=True):
            raise RuntimeError("Packaged launcher did not start")
        checks.append("platform-launcher")
        version = cli(root, "--version")
        if "CausalQA" not in version:
            raise RuntimeError("Unexpected version response")
        checks.append("cli-version")
        for document in root.rglob("*.md"):
            for target in re.findall(r"\[[^\]]+\]\(([^)]+)\)",document.read_text(encoding="utf-8")):
                if not target.startswith(("https://","http://","#")) and not document.parent.joinpath(target.split("#",1)[0]).is_file():
                    raise RuntimeError("Broken packaged documentation link: "+target)
        checks.append("portable-documentation-links")
        cli(root, "init", "--fixture", "orders", "--out", "my scenario")
        valid = json.loads(cli(root, "validate", "--scenario", "my scenario/scenario.json", "--policy", "my scenario/policy.json"))
        if not valid["valid"] or valid["steps"] < 1:
            raise RuntimeError("Generated plan is invalid")
        checks.append("init-and-validate")
        clean = json.loads(cli(root, "demo", "--fixture", "subscriptions", "--variant", "CLEAN", "--store", "smoke-runs"))
        defect = json.loads(cli(root, "demo", "--fixture", "orders", "--variant", "REFUND_SHORT", "--store", "smoke-runs", expected=2))
        for value, expected in ((clean, "PASS"), (defect, "REGRESSION")):
            identifier = value["id"]
            if not re.fullmatch(r"[a-f0-9-]{36}", identifier):
                raise RuntimeError("Unexpected evidence bundle ID")
            report_path=Path(value["reportPath"])
            if not report_path.is_absolute() or not report_path.samefile(root/"smoke-runs"/identifier/"report.html") or not report_path.is_file():
                raise RuntimeError("CLI reportPath does not point to the actual report")
            c = check_manifest(root / "smoke-runs" / identifier, expected)
            if expected == "REGRESSION" and "invariant|compensated-money" not in c["signatures"]:
                raise RuntimeError("Designated money oracle missing")
            cli(root, "gate", "--id", identifier, "--store", "smoke-runs", expected=0 if expected == "PASS" else 2)
            for fmt, suffix in (("html", "html"), ("json", "json"), ("csv", "csv"), ("junit", "xml")):
                file = identifier + "." + suffix
                cli(root, "report", "--id", identifier, "--store", "smoke-runs", "--format", fmt, "--out", file)
                if (root / file).stat().st_size == 0:
                    raise RuntimeError("Empty report export")
            checks.extend(("comparison-" + expected.lower(), "recomputed-gate-" + expected.lower(), "four-report-formats-" + expected.lower()))
        browser_server(root, checks)
        history = json.loads(cli(root, "history", "--store", "smoke-runs"))
        if len(history)!=2 or sum(c["status"] in {"PASS","EXPECTED_CHANGE"} for c in history)!=1 or sum(c["status"]=="REGRESSION" for c in history)!=1:
            raise RuntimeError("Unexpected clean-install history")
        checks.append("persistent-history")
        (root/"scenario.yaml").write_text("schemaVersion: 1\nname: packaged-yaml\nfixture: orders\nseed: 42\nsteps:\n  - id: create\n    op: CREATE\n    depends: []\n    args:\n      units: 1\n      price: 5000\n    required: true\n",encoding="utf-8")
        (root/"policy.yml").write_text("schemaVersion: 1\nnormalization: {}\ninvariants: []\n",encoding="utf-8")
        yaml_result=json.loads(cli(root,"validate","--scenario","scenario.yaml","--policy","policy.yml"))
        if yaml_result["valid"] is not True or yaml_result["steps"] != 1:
            raise RuntimeError("Packaged YAML compilation failed")
        checks.append("packaged-yaml-validation")
        repeated=json.loads(cli(root,"demo","--fixture","subscriptions","--variant","CLEAN","--store","smoke-runs"))
        result=json.loads(cli(root,"stability","--ids",clean["id"]+","+repeated["id"],"--store","smoke-runs"))
        if result["releaseAllowed"] is not True or result["stability"]["runs"]!=2:
            raise RuntimeError("Packaged stability decision incorrect")
        checks.append("packaged-independent-stability")
        cli(root,"stability","--ids",clean["id"]+","+clean["id"],"--store","smoke-runs",expected=3)
        checks.append("packaged-reused-evidence-blocked")
        # Save normalized reports only, not the random local server session.
        for value, label in ((clean, "clean"), (defect, "regression")):
            source = root / "smoke-runs" / value["id"]
            shutil.copytree(source, out / label / value["id"])
    return {"status": "PASS", "sourceCommit": commit, "jarSha256": m["files"]["causalqa.jar"],
            "archiveSha256": sha(archive), "archiveBytes": archive.stat().st_size,
            "platform": sys.platform, "checks": checks, "cleanInstallation": True}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--jar", type=Path, default=JAR,
                        help="Previously built Maven shaded JAR from this exact clean checkout")
    args = parser.parse_args()
    commit = revision()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    archive = pack(out, commit, args.jar.resolve(strict=True))
    result = smoke(archive, commit, out)
    if revision() != commit:
        raise RuntimeError("Source changed during packaging")
    write(out / "package-verification.json", result)
    (out / "SHA256SUMS.txt").write_text(sha(archive) + "  " + archive.name + "\n", encoding="ascii", newline="\n")
    print("CLEAN PACKAGE PASS", len(result["checks"]), "checks", flush=True)

if __name__ == "__main__":
    main()
