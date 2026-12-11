#!/usr/bin/env python3
"""Run exact source-bound verification and preserve every actual result."""
import argparse, json, os, subprocess, tempfile
from pathlib import Path
from build import ROOT, BUILD, tool, fingerprint, build

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--profile',choices=['unit','live','full'],default='full')
    parser.add_argument('--out',type=Path,required=True)
    parser.add_argument('--no-build',action='store_true')
    args=parser.parse_args()
    if not args.no_build:build()
    actual=fingerprint();expected=(BUILD/'source-fingerprint.txt').read_text().strip()
    if actual!=expected:raise SystemExit('Source changed after build; recompile before verification')
    output=args.out.resolve();output.parent.mkdir(parents=True,exist_ok=True)
    if output.exists():raise SystemExit('Use a new empty evidence directory')
    with tempfile.TemporaryDirectory(prefix='causalqa-verification-') as cwd:
        result=subprocess.run([tool('java'),'-Xmx1024m','-cp',os.pathsep.join([str(BUILD/'causalqa.jar'),str(BUILD/'test-classes')]),'io.causalqa.verification.VerificationMain',args.profile,str(output),actual],cwd=cwd)
    if not (output/'results.json').is_file():raise SystemExit('Missing executed verification evidence')
    report=json.loads((output/'results.json').read_text())
    if report['sourceFingerprint']!=actual:raise SystemExit('Verification source mismatch')
    return result.returncode or int(report['failed']!=0 or report['skipped']!=0)

if __name__=='__main__':raise SystemExit(main())
