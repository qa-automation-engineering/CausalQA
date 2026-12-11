#!/usr/bin/env python3
"""Aggregate three independent fresh hosted Maven/package verification jobs."""
from pathlib import Path
import argparse, hashlib, json, re

def load(path):return json.loads(path.read_text(encoding="utf-8"))
def require(value,message):
    if not value:raise RuntimeError(message)
def sha(path):return hashlib.sha256(path.read_bytes()).hexdigest()
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--evidence",type=Path,required=True);p.add_argument("--revision",required=True);p.add_argument("--out",type=Path,required=True)
    a=p.parse_args()
    require(re.fullmatch("[a-f0-9]{40}",a.revision),"Invalid source revision")
    rows=[];names=set()
    for folder in sorted(a.evidence.iterdir()):
        if not folder.is_dir():continue
        name=folder.name
        require(name in {"candidate-linux-1","candidate-linux-2","candidate-windows"},"Unexpected job artifact")
        require(name not in names,"Duplicate job artifact");names.add(name)
        m=load(folder/"maven/summary.json");q=load(folder/"package/package-verification.json")
        require(m["status"]==q["status"]=="PASS" and q["cleanInstallation"] is True,"Unsuccessful verification")
        require(m["sourceCommit"]==q["sourceCommit"]==a.revision,"Source mismatch")
        t=m["tests"]
        require(t["tests"]>=400 and not any(t[k] for k in ("failures","errors","skipped")),"Failed or incomplete regression")
        require(m["algorithmicCore"]["LINE"]["percent"]>=85 and m["algorithmicCore"]["BRANCH"]["percent"]>=75,"Core coverage below budget")
        require(m["jarSha256"]==q["jarSha256"],"Package not built from verified JAR")
        require(sha(folder/"maven/junit.xml")==m["junitSha256"] and sha(folder/"maven/jacoco.xml")==m["coverageSha256"],"Test/coverage report digest mismatch")
        require(sha(folder/"package/CausalQA-portable.zip")==q["archiveSha256"],"Archive digest mismatch")
        require(q["platform"]==("win32" if name.endswith("windows") else "linux"),"Unexpected verification platform")
        rows.append({"job":name,"tests":t["tests"],"coreLines":m["algorithmicCore"]["LINE"]["percent"],"coreBranches":m["algorithmicCore"]["BRANCH"]["percent"],"packageChecks":len(q["checks"]),"jarSha256":q["jarSha256"],"archiveSha256":q["archiveSha256"]})
    require(names=={"candidate-linux-1","candidate-linux-2","candidate-windows"} and len(rows)==3,"Three independent hosted artifacts required")
    require(len({x["tests"] for x in rows})==1,"Test catalogue differs between platforms")
    a.out.mkdir(parents=True,exist_ok=False)
    summary={"status":"PASS","sourceCommit":a.revision,"scope":"Three fresh full Maven regressions and clean portable installation; not a declaration of full original specification acceptance","jobs":rows,"totalExecutions":sum(x["tests"] for x in rows)}
    (a.out/"summary.json").write_text(json.dumps(summary,indent=2)+"\n",encoding="utf-8",newline="\n")
    print("DISTRIBUTION GATE PASS",summary["totalExecutions"],"executions")
if __name__=="__main__":main()
