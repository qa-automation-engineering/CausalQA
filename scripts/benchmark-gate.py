#!/usr/bin/env python3
"""Run the fixed synthetic workload against budgets declared before this release run."""
import argparse, json, os, subprocess, sys
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--out',type=Path,required=True);a=p.parse_args();out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
budgets={'p95Ms':{'1000':100,'10000':500,'100000':2000},'usedHeapAfterSampleBytes':900*1024*1024,'maxHeapBytes':1024*1024*1024,'measurement':'Nearest rank over five samples after two warmups; heap samples are not peak RSS','baselineReference':'docs/evidence/benchmark.json','scope':'Synthetic keyed comparison and explicit causal frontier, not service throughput'}
(out/'budgets.json').write_text(json.dumps(budgets,indent=2)+'\n')
subprocess.run([sys.executable,str(ROOT/'scripts/benchmark.py'),'--out',str(out/'measurements.json')],check=True,cwd=ROOT)
data=json.loads((out/'measurements.json').read_text());results=data['results'];assert len(results)==6
assert {(r['algorithm'],r['records']) for r in results}=={(algorithm,n) for algorithm in ['keyed semantic comparison','causal frontier'] for n in [1000,10000,100000]}
violations=[]
for row in results:
 if row['p95Ms']>budgets['p95Ms'][str(row['records'])]:violations.append({'algorithm':row['algorithm'],'records':row['records'],'reason':'latency','measured':row['p95Ms']})
 if max(row['usedHeapAfterSamplesBytes'])>budgets['usedHeapAfterSampleBytes']:violations.append({'algorithm':row['algorithm'],'records':row['records'],'reason':'heap-sample'})
 if row['maxHeapBytes']>budgets['maxHeapBytes']:violations.append({'reason':'configured-heap'})
summary={'status':'FAIL' if violations else 'PASS','sourceCommit':subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),'sourceFingerprint':data['sourceFingerprint'],'violations':violations,'budgets':budgets}
(out/'summary.json').write_text(json.dumps(summary,indent=2)+'\n');print('BENCHMARK',summary['status']);raise SystemExit(bool(violations))
