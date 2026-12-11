#!/usr/bin/env python3
"""Verify CausalQA against the pinned, owned, synthetic OrderFlow lab in fresh Docker environments.

This runner is a fixed acceptance experiment, not a generic endpoint runner. It never writes
to a user's existing checkout or starts a lab if its fixed loopback ports are occupied.
The deliberately faulty candidate exists only in a temporary test checkout.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import time
import uuid

ORDERFLOW_REVISION = "34e256f0830dfabd531586fa3ba5e1fe5c1ced03"
SERVICES = ("order", "inventory", "payment", "delivery", "notification")
PORTS = (8080, 15432, 19090, 19092, 13000, 16686)
KEYS = ("POSTGRES_PASSWORD", "DB_ORDER_PASSWORD", "DB_INVENTORY_PASSWORD",
        "DB_PAYMENT_PASSWORD", "DB_DELIVERY_PASSWORD", "DB_NOTIFICATION_PASSWORD",
        "DB_READER_PASSWORD", "ALICE_PASSWORD", "BOB_PASSWORD", "OPS_PASSWORD", "GRAFANA_PASSWORD")


def run(args, cwd=None, env=None, timeout=600, capture=False, log=None):
    if capture and log is not None:
        raise ValueError("Choose one output mode")
    return subprocess.run([str(x) for x in args], cwd=cwd, env=env, timeout=timeout,
                          check=True, text=True, encoding="utf-8", errors="replace",
                          stdout=subprocess.PIPE if capture else log,
                          stderr=subprocess.PIPE if capture else log).stdout


def git(root, *args):
    return run(["git", "-C", root, *args], capture=True, timeout=60).strip()


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def dump(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def ports_are_free():
    # A previous owned lab has already passed container/volume cleanup.
    # Linux TIME_WAIT may survive a clean shutdown. Probe bind AND listen;
    # never stop or replace an unrelated listener.
    deadline = time.monotonic() + 75
    while True:
        try:
            for port in PORTS:
                with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
                    if os.name != "nt":
                        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                    listener.bind(("127.0.0.1", port))
                    listener.listen(1)
            return
        except OSError as exc:
            if time.monotonic() >= deadline:
                raise RuntimeError(f"Local lab port {port} still unavailable") from exc
            time.sleep(1)


def fresh_source(source, dest):
    run(["git", "clone", "--no-hardlinks", "--no-checkout", source, dest], timeout=120)
    git(dest, "checkout", "--detach", ORDERFLOW_REVISION)
    if git(dest, "rev-parse", "HEAD") != ORDERFLOW_REVISION or git(dest, "status", "--porcelain"):
        raise RuntimeError("Pinned OrderFlow source is not clean")


def synthetic_refund_variant(source):
    path = source / "services/payment-service/src/main/java/io/orderflow/payment/PaymentService.java"
    content = path.read_text(encoding="utf-8")
    before = 'l.captured(),l.refunded(),l.status().name(),m.orderId());'
    after = 'l.captured(),m.type().equals("REFUND") ? l.refunded() - 500 : l.refunded(),l.status().name(),m.orderId());'
    if content.count(before) != 1:
        raise RuntimeError("Controlled synthetic variant anchor mismatch")
    path.write_text(content.replace(before, after), encoding="utf-8", newline="\n")
    git(source, "add", path.relative_to(source).as_posix())
    git(source, "-c", "user.name=CausalQA synthetic verification",
        "-c", "user.email=verification@example.invalid", "commit", "-m",
        "Test-only controlled incomplete refund")
    changed = git(source, "diff", "--name-only", ORDERFLOW_REVISION, "HEAD").splitlines()
    if changed != [path.relative_to(source).as_posix()] or git(source, "status", "--porcelain"):
        raise RuntimeError("Unexpected controlled-variant changes")
    return git(source, "rev-parse", "HEAD")


def lab_run(source, output, jar, tag, project, build, logdir):
    ports_are_free()
    if not re.fullmatch(r"causalqaof-[a-f0-9]{12}", project):
        raise RuntimeError("Invalid owned Compose project")
    if git(source, "status", "--porcelain"):
        raise RuntimeError("Lab source must be clean")
    revision = git(source, "rev-parse", "HEAD")
    if (source / ".env").exists():
        raise RuntimeError("Refusing to reuse credentials")
    run(["bash", "scripts/init-env.sh"], cwd=source, timeout=30)
    credentials = {}
    for line in (source / ".env").read_text(encoding="ascii").splitlines():
        key, val = line.split("=", 1)
        if key not in KEYS or key in credentials or not re.fullmatch(r"[0-9a-f]{48}", val):
            raise RuntimeError("Unexpected local fixture credentials")
        credentials[key] = val
    if set(credentials) != set(KEYS):
        raise RuntimeError("Missing local fixture credentials")
    env = os.environ.copy()
    # Ignore inherited Compose settings so this runner owns exactly its declared project.
    for key in list(env):
        if key.startswith("COMPOSE_") or key in KEYS:
            del env[key]
    env.update(credentials)
    env.update(CAUSALQA_ORDERFLOW_READER_PASSWORD=credentials["DB_READER_PASSWORD"],
               CAUSALQA_ORDERFLOW_ALICE_PASSWORD=credentials["ALICE_PASSWORD"],
               CAUSALQA_ORDERFLOW_OPS_PASSWORD=credentials["OPS_PASSWORD"])
    override = logdir / (project + ".yaml")
    lines = ["services:"]
    for service in SERVICES:
        lines.extend(["  " + service + ":", "    image: " + tag])
        if service == "inventory":
            lines.extend(["    ports:", '      - "127.0.0.1:19090:9090"'])
    override.write_text("\n".join(lines) + "\n", encoding="utf-8")
    compose = ["docker", "compose", "-p", project, "-f", source / "docker-compose.yml",
               "-f", override, "--env-file", source / ".env"]
    started = False
    try:
        # The original Dockerfile builds all five real applications. No replacement services.
        if build:
            print("Building pinned local synthetic OrderFlow image", flush=True)
            with (logdir / (project + "-build.log")).open("w", encoding="utf-8") as log:
                run(compose + ["build", "order"], cwd=source, env=env, timeout=900, log=log)
        started = True
        print("Starting isolated OrderFlow services", flush=True)
        with (logdir / (project + "-startup.log")).open("w", encoding="utf-8") as log:
            run(compose + ["up", "--no-build", "-d", "--wait", "--wait-timeout", "300"],
                cwd=source, env=env, timeout=420, log=log)
        ps = run(compose + ["ps", "--status", "running", "--services"],
                 cwd=source, env=env, capture=True, timeout=30).splitlines()
        if not set(SERVICES).issubset(ps):
            raise RuntimeError("Five backend services not running")
        run(["java", "-Xmx384m", "-jar", jar, "capture-orderflow-live",
             "--version", revision, "--confirm", "owned-test-lab", "--out", output],
            env=env, timeout=360)
        result = load(output / "run.json")
        if result["version"] != revision or result["outcome"] != "COMPLETE" or len(result["observations"]) != 15:
            raise RuntimeError("Incomplete live observation evidence")
        if git(source, "rev-parse", "HEAD") != revision or git(source, "status", "--porcelain"):
            raise RuntimeError("Lab sources changed during run")
        return {"sourceRevision": revision, "composeProject": project,
                "runId": result["runId"], "observations": len(result["observations"]),
                "services": sorted(SERVICES), "captureSha256": hashlib.sha256((output / "manifest.json").read_bytes()).hexdigest()}
    finally:
        if started:
            with (logdir / (project + "-teardown.log")).open("w", encoding="utf-8") as log:
                run(compose + ["down", "--volumes", "--remove-orphans"], cwd=source,
                    env=env, timeout=120, log=log)
            remaining = run(["docker", "ps", "-aq", "--filter", "label=com.docker.compose.project=" + project],
                            capture=True, timeout=30).strip()
            volumes = run(["docker", "volume", "ls", "-q", "--filter", "label=com.docker.compose.project=" + project],
                          capture=True, timeout=30).strip()
            if remaining or volumes:
                raise RuntimeError("Owned lab cleanup incomplete")
        (source / ".env").unlink(missing_ok=True)
        print("Owned lab stopped and its volumes removed", flush=True)


def compare(jar, baseline, candidate, store, expected):
    completed = subprocess.run(["java", "-Xmx256m", "-jar", str(jar), "compare-orderflow-live",
                                "--baseline", str(baseline), "--candidate", str(candidate),
                                "--store", str(store)], capture_output=True, text=True, encoding="utf-8",
                               errors="replace", timeout=60)
    if completed.returncode != expected:
        # Preserve the report even if the decision is wrong, without dumping raw service logs.
        raise RuntimeError(f"Comparison exit {completed.returncode}; expected {expected}")
    meta = json.loads(completed.stdout.strip().splitlines()[-1])
    bundle = store / meta["id"]
    result = load(bundle / "comparison.json")
    if not result["complete"] or result["releaseAllowed"] != (expected == 0):
        raise RuntimeError("Unexpected release decision")
    if expected == 2 and ("invariant|full-refund" not in result["signatures"]
                          or "invariant|http-refund-complete" not in result["signatures"]):
        raise RuntimeError("Controlled financial regression was not detected by both designated oracles")
    gate = subprocess.run(["java", "-Xmx256m", "-jar", str(jar), "gate", "--id", meta["id"],
                           "--store", str(store)], capture_output=True, text=True, timeout=60)
    if gate.returncode != expected:
        raise RuntimeError("Stored comparison gate did not reproduce decision")
    return {"bundle": meta["id"], "status": result["status"], "complete": result["complete"],
            "releaseAllowed": result["releaseAllowed"], "signatures": result["signatures"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    source, jar, out = args.source.resolve(), args.jar.resolve(), args.out.resolve()
    if not jar.is_file() or git(source, "rev-parse", "HEAD") != ORDERFLOW_REVISION:
        raise RuntimeError("Expected the pinned OrderFlow checkout and CausalQA Maven JAR")
    if git(source, "status", "--porcelain"):
        raise RuntimeError("Input source checkout must be clean")
    out.mkdir(parents=True, exist_ok=False)
    nonce = uuid.uuid4().hex[:12]
    tags = ["causalqa-orderflow:base-" + nonce, "causalqa-orderflow:candidate-" + nonce]
    results = {}
    with tempfile.TemporaryDirectory(prefix="causalqa-orderflow-") as tmp:
        root = Path(tmp)
        logs = root / "logs"
        logs.mkdir()
        try:
            baseline, control, candidate = root / "baseline", root / "control", root / "candidate"
            for target in (baseline, control, candidate):
                fresh_source(source, target)
            mutant = synthetic_refund_variant(candidate)
            for label, src, tag, build in (("baseline", baseline, tags[0], True),
                                          ("control", control, tags[0], False),
                                          ("candidate", candidate, tags[1], True)):
                print("Executing", label, flush=True)
                project = "causalqaof-" + uuid.uuid4().hex[:12]
                results[label] = lab_run(src, out / label, jar, tag, project, build, logs)
                results[label]["cleanup"] = "PASS"
                dump(out / "executed-environments.json", results)
            if results["candidate"]["sourceRevision"] != mutant or len({v["runId"] for v in results.values()}) != 3:
                raise RuntimeError("Source or run identity mismatch")
            store = out / "comparisons"
            store.mkdir()
            control_result = compare(jar, out / "baseline", out / "control", store, 0)
            defect_result = compare(jar, out / "baseline", out / "candidate", store, 2)
            dump(out / "summary.json", {
                "status": "PASS", "scope": "Full OrderFlow lifecycle in three separate disposable environments",
                "causalqaSource": git(Path(__file__).resolve().parents[2], "rev-parse", "HEAD"),
                "causalqaJarSha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                "orderflowBaseline": ORDERFLOW_REVISION, "orderflowControlledCandidate": mutant,
                "executed": results, "cleanControl": control_result, "controlledDefect": defect_result,
                "notes": "Synthetic minor units. Trace completeness refers to exported explicit entry-span relationships, not every internal action."
            })
            print("LIVE ORDERFLOW ACCEPTANCE PASS", flush=True)
        finally:
            # Remove only images tagged by this invocation.
            for tag in tags:
                subprocess.run(["docker", "image", "rm", tag], capture_output=True, timeout=60)


if __name__ == "__main__":
    main()
