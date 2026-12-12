#!/usr/bin/env python3
"""Exercise the actual local CausalQA browser application in an isolated Chrome session."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import time
import urllib.request
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from html.parser import HTMLParser

from playwright.sync_api import sync_playwright, expect


class ReportText(HTMLParser):
    """Compare report content even when installed browser protection injects a script."""
    def __init__(self):
        super().__init__()
        self.hidden = 0
        self.parts = []
    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.hidden += 1
    def handle_endtag(self, tag):
        if tag in ("script", "style"):
            self.hidden -= 1
    def handle_data(self, data):
        if not self.hidden:
            self.parts.append(data)
    @classmethod
    def text(cls, raw):
        parser = cls()
        parser.feed(raw.decode("utf-8"))
        return " ".join(" ".join(parser.parts).split())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--channel", default="chrome", choices=("chrome", "chromium"))
    args = parser.parse_args()
    out, jar = args.out.resolve(), args.jar.resolve()
    out.mkdir(parents=True, exist_ok=False)
    if not jar.is_file():
        raise RuntimeError("Packaged application required")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else "java"
    proc = subprocess.Popen([java, "-Xmx384m", "-jar", str(jar), "serve", "--port", str(port),
                             "--store", str(out / "bundles")], stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    origin = f"http://127.0.0.1:{port}"
    servers = []
    seen = []
    slow_started = threading.Event()
    def service(candidate):
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                raw = self.rfile.read(int(self.headers.get('Content-Length', '0'))).decode()
                seen.append(raw)
                if self.path == "/slow":
                    slow_started.set()
                    time.sleep(3)
                data = raw.replace('9007199254740993.01', '9007199254740993.02') if candidate else raw
                encoded = data.encode()
                self.send_response(200)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(encoded)))
                self.end_headers()
                try: self.wfile.write(encoded)
                except (BrokenPipeError, ConnectionResetError): pass
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        servers.append(server)
        return {'baseUri': 'http://127.0.0.1:' + str(server.server_port), 'version': 'candidate' if candidate else 'baseline'}
    baseline_env, candidate_env = service(False), service(True)
    checks = []
    errors = []

    def done(name):
        checks.append(name)
        print("PASS", name, flush=True)

    try:
        deadline = time.monotonic() + 30
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        while time.monotonic() < deadline:
            if proc.poll() is not None:
                raise RuntimeError("Local application stopped")
            try:
                with opener.open(origin, timeout=1) as response:
                    if response.status == 200:
                        break
            except OSError:
                time.sleep(.2)
        else:
            raise RuntimeError("Local application readiness timeout")
        with sync_playwright() as pw:
            options = {"headless": True}
            if args.channel == "chrome":
                options["channel"] = "chrome"
            browser = pw.chromium.launch(**options)
            context = browser.new_context(viewport={"width": 1440, "height": 900}, accept_downloads=True)
            page = context.new_page()
            page.on("pageerror", lambda exc: errors.append(str(exc)))
            page.goto(origin, wait_until="domcontentloaded")
            expect(page.locator("#status")).to_contain_text("ready", timeout=15000)
            expect(page.locator("#decision")).to_have_text("Not run")
            expect(page.locator("#run")).to_be_enabled()
            expect(page.locator("#diffCount")).to_have_text("—")
            expect(page.locator(".demo-note")).to_contain_text("deliberately")
            expect(page.locator("#compare")).to_contain_text("No comparison yet")
            with context.expect_page() as popup:
                page.get_by_role("link", name="Quick start", exact=True).click()
            help_page = popup.value
            expect(help_page.get_by_role("heading", level=1)).to_contain_text("first run")
            help_page.get_by_role("link", name="По-русски").click()
            expect(help_page.get_by_role("heading", level=1)).to_contain_text("первый запуск")
            help_page.screenshot(path=str(out / "quickstart-russian.png"), full_page=True)
            help_page.close()
            done("included-example-and-offline-help")
            page.locator('nav button[data-tab="settings"]').click()
            limit = page.get_by_label("Maximum displayed rows")
            limit.fill("")
            limit.press_sequentially("250")
            expect(limit).to_have_value("250")
            limit.blur()
            limit.fill("0")
            limit.blur()
            expect(limit).to_have_value("250")
            expect(page.locator("#settings")).to_contain_text("previous row limit is kept")
            page.reload()
            expect(page.locator("#status")).to_contain_text("ready", timeout=15000)
            page.locator('nav button[data-tab="settings"]').click()
            expect(page.get_by_label("Maximum displayed rows")).to_have_value("250")
            done("row-limit-normal-typing-validation-and-persistence")
            page.locator('nav button[data-tab="compare"]').click()
            page.locator("#seed").fill("77")
            expect(page.locator("#run")).to_be_disabled()
            expect(page.locator("#decision")).to_have_text("Not run")
            page.locator("#loadPlan").click()
            expect(page.locator("#run")).to_be_enabled()
            assert json.loads(page.locator("#scenario").input_value())["seed"] == 77
            page.locator("#seed").fill("42")
            page.locator("#loadPlan").click()
            expect(page.locator("#run")).to_be_enabled()
            assert json.loads(page.locator("#scenario").input_value())["seed"] == 42
            done("seed-must-be-applied-before-execution")
            done("initial-workspace")
            page.locator("#variant").select_option("CLEAN")
            page.locator("#run").click()
            expect(page.locator("#status")).to_contain_text("Comparison saved", timeout=120000)
            assert page.locator("#decision").inner_text() in ("PASS", "EXPECTED_CHANGE")
            done("clean-comparison")
            page.locator("#variant").select_option("REFUND_SHORT")
            expect(page.locator("#decision")).to_have_text("Not run")
            expect(page.locator("#report")).to_be_hidden()
            page.locator("#run").click()
            expect(page.locator("#status")).to_contain_text("Comparison saved", timeout=120000)
            expect(page.locator("#decision")).to_have_text("REGRESSION")
            expect(page.locator("#releaseDecision")).to_have_text("Release blocked")
            expect(page.locator("#invariantRows tr").filter(has_text="compensated-money")).to_contain_text("FAIL")
            done("financial-regression")
            page.locator('nav button[data-tab="settings"]').click()
            page.get_by_role("textbox", name="Search", exact=True).fill("unmatched-observation")
            page.locator('nav button[data-tab="compare"]').click()
            expect(page.locator("#compare")).to_contain_text("No differences match the search filter")
            expect(page.locator("#decision")).to_have_text("REGRESSION")
            expect(page.locator("#diffCount")).to_have_text("2")
            expect(page.locator(".filter-note")).to_contain_text("unmatched-observation")
            page.get_by_role("button", name="Clear search", exact=True).click()
            expect(page.locator(".filter-note")).to_have_count(0)
            expect(page.locator("#compare")).to_contain_text("refunded")
            done("filter-cannot-disguise-regression")
            page.screenshot(path=str(out / "regression-desktop.png"))
            report = page.locator("#report").get_attribute("href")
            assert report and report.startswith("/report/")
            bundle_id = report.rsplit("/", 1)[-1]
            for fmt, expected in (("json", "application/json"), ("csv", "text/csv"), ("junit", "application/xml"), ("html", "text/html")):
                response = page.request.get(origin + f"/export/{bundle_id}/{fmt}")
                assert response.ok and response.headers["content-type"].startswith(expected)
                assert len(response.body()) > 0
                done("export-" + fmt)
                export_id = {"json": "exportJson", "csv": "exportCsv", "junit": "exportJunit", "html": "exportHtml"}[fmt]
                with page.expect_download() as downloading:
                    page.locator("#" + export_id).click()
                download = downloading.value
                assert download.failure() is None
                destination = out / ("download-" + download.suggested_filename)
                download.save_as(destination)
                downloaded = destination.read_bytes()
                if fmt == "html":
                    assert ReportText.text(downloaded) == ReportText.text(response.body())
                    assert "REGRESSION" in ReportText.text(downloaded)
                else:
                    assert downloaded == response.body()
                done("download-click-" + fmt)
            report_page = context.new_page()
            report_page.goto(origin + report)
            expect(report_page.locator("body")).to_contain_text("REGRESSION")
            report_page.close()
            done("open-saved-html-report")
            page.locator('nav button[data-tab="graph"]').click()
            assert page.locator(".graph-node").count() > 0
            done("causal-graph")
            page.locator('nav button[data-tab="compare"]').click()
            page.locator("#signature").select_option("invariant|compensated-money")
            page.locator("#minimize").click()
            expect(page.locator("#minimizeResult")).to_contain_text("fresh reproduction verified", timeout=150000)
            done("reproduced-minimization")
            page.locator('nav button[data-tab="editor"]').click()
            page.locator("#validate").click()
            expect(page.locator("#validation")).to_contain_text("Valid", timeout=15000)
            done("scenario-validation")
            page.locator('nav button[data-tab="projects"]').click()
            page.locator("#projectName").fill("Refund verification")
            page.locator("#saveProject").click()
            expect(page.locator("#projectStatus")).to_contain_text("Saved", timeout=15000)
            expect(page.locator("#projectRows")).to_contain_text("Refund verification")
            page.locator("#projectRows button").first.click()
            expect(page.locator("#editor")).to_be_visible(timeout=15000)
            expect(page.locator("#decision")).to_have_text("Not run")
            done("save-and-reload-project")
            page.locator('nav button[data-tab="compare"]').click()
            page.locator("#journey").select_option("lifecycle")
            expect(page.locator("#status")).to_contain_text("18 steps", timeout=15000)
            expect(page.locator("#fixture")).to_have_value("subscriptions")
            expect(page.locator("#decision")).to_have_text("Not run")
            expect(page.locator("#report")).to_be_hidden()
            done("new-plan-clears-previous-release-decision")
            page.locator("#variant").select_option("CLEAN")
            page.locator("#run").click()
            expect(page.locator("#status")).to_contain_text("Comparison saved", timeout=120000)
            assert page.locator("#decision").inner_text() in ("PASS", "EXPECTED_CHANGE")
            done("distributed-subscription-lifecycle")
            page.locator('nav button[data-tab="history"]').click()
            expect(page.locator("#historyRows")).to_contain_text("REGRESSION", timeout=15000)
            done("persisted-history")
            page.locator("#historyRows tr").filter(has_text="REGRESSION").first.get_by_role("button", name="Inspect", exact=True).click()
            expect(page.locator("#status")).to_contain_text("Viewing a saved comparison")
            expect(page.locator("#decision")).to_have_text("REGRESSION")
            done("history-inspection-identifies-saved-evidence")
            page.locator('nav button[data-tab="compare"]').click()
            assert page.locator('nav button[data-tab]').count() == 13
            for button in page.locator('nav button[data-tab]').all():
                button.click()
                expect(page.locator('section.view:visible')).to_have_count(1)
            done('all-thirteen-sections')
            page.locator('nav button[data-tab="environments"]').click()
            page.locator('#executionSource').select_option('http')
            page.locator('#baselineEnvironment').fill(json.dumps(baseline_env))
            page.locator('#candidateEnvironment').fill(json.dumps(candidate_env))
            page.locator('nav button[data-tab="editor"]').click()
            workflow = '{"schemaVersion":2,"name":"exact-browser-money","seed":42,"steps":[{"id":"echo","component":"ledger","depends":[],"method":"POST","path":"/echo","body":{"amount":9007199254740993.01},"responseSchema":{"type":"object","required":["amount"],"properties":{"amount":{"type":"number"}}}}]}'
            page.locator('#scenario').fill(workflow)
            page.locator('#policy').fill('{"schemaVersion":1,"normalization":{},"invariants":[]}')
            page.locator('#validate').click()
            expect(page.locator('#validation')).to_contain_text('Valid')
            page.locator('nav button[data-tab="compare"]').click()
            expect(page.locator('#run')).to_be_disabled()
            done('workflow-requires-explicit-owned-environments')
            page.locator('nav button[data-tab="environments"]').click()
            page.locator('#ownedConfirm').check()
            page.locator('nav button[data-tab="compare"]').click()
            page.locator('#run').click()
            expect(page.locator('#status')).to_contain_text('Comparison saved', timeout=30000)
            expect(page.locator('#decision')).to_have_text('REGRESSION')
            expect(page.locator('#compare')).to_contain_text('9007199254740993.01')
            expect(page.locator('#compare')).to_contain_text('9007199254740993.02')
            assert len(seen) == 2 and all('9007199254740993.01' in body for body in seen)
            done('real-http-workflow-preserves-exact-money')
            page.locator('nav button[data-tab="projects"]').click()
            page.locator('#projectName').fill('Exact workflow')
            page.locator('#saveProject').click()
            expect(page.locator('#projectStatus')).to_contain_text('Saved')
            page.locator('#projectRows tr').filter(has_text='Exact workflow').get_by_role('button', name='Open').click()
            expect(page.locator('#scenario')).to_contain_text('9007199254740993.01')
            done('workflow-project-roundtrip-preserves-decimals')
            page.locator('#scenario').fill(workflow.replace('/echo', '/slow'))
            page.locator('nav button[data-tab="environments"]').click()
            page.locator('#ownedConfirm').check()
            page.locator('nav button[data-tab="compare"]').click()
            page.locator('#run').click()
            until = time.monotonic() + 10
            while not slow_started.is_set() and time.monotonic() < until:
                page.wait_for_timeout(50)
            assert slow_started.is_set(), 'Owned slow operation did not start'
            page.locator('nav button[data-tab="execution"]').click()
            page.get_by_role('button', name='Cancel execution').click()
            expect(page.locator('#execution h2')).to_have_text('CANCELLED', timeout=15000)
            latest = page.request.get(origin + '/api/jobs/' + page.evaluate("localStorage.getItem('causalqa-job')")).json()
            assert latest['status'] == 'CANCELLED' and not latest.get('result')
            expect(page.locator('#decision')).to_have_text('Not run')
            done('cancelled-workflow-never-becomes-a-release-decision')
            page.reload()
            expect(page.locator('#status')).to_contain_text('ready', timeout=15000)
            page.locator('nav button[data-tab="history"]').click()
            expect(page.locator('#historyRows')).to_contain_text('REGRESSION')
            page.locator('nav button[data-tab="execution"]').click()
            expect(page.locator('#execution')).to_contain_text('COMPLETED')
            done('reload-retains-jobs-and-history')
            page.locator('nav button[data-tab="compare"]').click()
            page.set_viewport_size({"width": 390, "height": 844})
            page.screenshot(path=str(out / "workspace-mobile.png"))
            assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth + 1")
            expect(page.locator("#run")).to_be_visible()
            done("mobile-layout")
            assert not errors, "Browser JavaScript errors: " + "; ".join(errors)
            done("no-browser-exceptions")
            version = browser.version
            context.close()
            browser.close()
        result = {"status": "PASS", "browserVersion": version, "checks": checks,
                  "jarSha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                  "screenshots": {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in out.glob("*.png")},
                  "scope": "Real browser, local packaged CausalQA workspace, synthetic owned environments"}
        (out / "browser-summary.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print("BROWSER ACCEPTANCE PASS", len(checks), flush=True)
    finally:
        for server in servers:
            server.shutdown()
            server.server_close()
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=10)


if __name__ == "__main__":
    main()