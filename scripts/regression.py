#!/usr/bin/env python3
"""Run three independent full verification JVMs; retain failed attempts and block on any failure."""
import argparse, json, subprocess, sys
from pathlib import Path
from build import ROOT, BUILD, build, fingerprint
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=Path,required=True);a=p.parse_args()
root=a.out.resolve();root.mkdir(parents=True,exist_ok=False)
build();fp=fingerprint();results=[]
for i in range(1,4):
    out=root/f'run-{i}'
    r=subprocess.run([sys.executable,str(ROOT/'scripts/verify.py'),'--no-build','--profile','full','--out',str(out)])
    if not (out/'results.json').is_file():raise SystemExit('Run lacks executed evidence')
    data=json.loads((out/'results.json').read_text())
    results.append({'run':i,'exit':r.returncode,'executed':data['executed'],'passed':data['passed'],'failed':data['failed'],'skipped':data['skipped'],'sourceFingerprint':data['sourceFingerprint']})
    if data['sourceFingerprint']!=fp:raise SystemExit('Source mismatch')
(root/'regression-summary.json').write_text(json.dumps({'sourceFingerprint':fp,'runs':results,'technicalProfilePass':all(x['exit']==0 and x['failed']==0 and x['skipped']==0 for x in results)},indent=2)+'\n')
raise SystemExit(int(any(x['exit']!=0 or x['failed'] or x['skipped'] for x in results)))
