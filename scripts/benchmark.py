#!/usr/bin/env python3
"""Execute Java algorithm benchmarks, independent of fixture service latency."""
import argparse, os, subprocess
from pathlib import Path
from build import ROOT, BUILD, tool, fingerprint, build
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=Path,required=True);p.add_argument('--no-build',action='store_true');a=p.parse_args()
if not a.no_build:build()
if fingerprint()!=(BUILD/'source-fingerprint.txt').read_text().strip():raise SystemExit('Build is stale')
subprocess.run([tool('java'),'-Xmx1024m','-cp',os.pathsep.join([str(BUILD/'causalqa.jar'),str(BUILD/'test-classes')]),'io.causalqa.verification.Benchmarks',str(a.out.resolve()),fingerprint()],check=True,cwd=ROOT)
