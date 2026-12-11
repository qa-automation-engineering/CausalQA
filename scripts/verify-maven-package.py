#!/usr/bin/env python3
"""Verify executed Maven reports and algorithmic coverage, preserving exact source provenance."""
from pathlib import Path
import argparse, hashlib, json, os, re, shutil, subprocess
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
CORE=("causalqa-core","causalqa-scenario","causalqa-diff","causalqa-invariants",
      "causalqa-causality","causalqa-classification","causalqa-replay","causalqa-minimizer")
def require(value,message):
    if not value:raise RuntimeError(message)
def git(*args):
    return subprocess.check_output(["git","-C",str(ROOT),*args],text=True,encoding="utf-8").strip()
def sha(path):return hashlib.sha256(path.read_bytes()).hexdigest()
def measure(groups,kind):
    counters=[g.find("counter[@type='"+kind+"']") for g in groups]
    require(all(c is not None for c in counters),"Missing "+kind+" counter")
    covered=sum(int(c.attrib["covered"]) for c in counters)
    missed=sum(int(c.attrib["missed"]) for c in counters)
    require(covered+missed>0,"Empty coverage counter")
    return {"covered":covered,"missed":missed,"percent":round(100*covered/(covered+missed),2)}
def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out",type=Path,required=True)
    a=parser.parse_args()
    commit=git("rev-parse","HEAD")
    require(re.fullmatch("[a-f0-9]{40}",commit) and not git("status","--porcelain"),"Expected clean revision")
    require(not os.environ.get("GITHUB_SHA") or commit==os.environ["GITHUB_SHA"],"Hosted checkout mismatch")
    cli=ROOT/"causalqa-cli/target"
    xml=cli/"surefire-reports/TEST-io.causalqa.verification.MavenVerificationTest.xml"
    tests=ET.parse(xml).getroot()
    suites=[ET.parse(f).getroot() for f in sorted(xml.parent.glob("TEST-*.xml"))]
    require(bool(suites),"No executed Maven suites")
    numbers={k:sum(int(suite.get(k,"0")) for suite in suites) for k in ("tests","failures","errors","skipped")}
    cases=[case for suite in suites for case in suite.findall("testcase")]
    require(numbers["tests"]>=400 and len(cases)==numbers["tests"],"Full executed test catalogue incomplete")
    require(not any(numbers[k] for k in ("failures","errors","skipped")),"Failed or skipped test")
    require(all(c.find("failure") is None and c.find("error") is None and c.find("skipped") is None for c in cases),"Case failure or skip")
    names=[(c.get("classname"),c.get("name")) for c in cases]
    require(len(set(names))==len(names),"Duplicate JUnit test identity")
    props={p.get("name"):p.get("value") for p in tests.findall("./properties/property")}
    require(props.get("causalqa.test.profile")=="full","Not a full Maven profile")
    coverage=cli/"site/jacoco-aggregate/jacoco.xml"
    report=ET.parse(coverage).getroot()
    groups={g.get("name"):g for g in report.findall("group")}
    require(all(x in groups for x in CORE),"Algorithmic module absent from aggregate report")
    core={t:measure([groups[n] for n in CORE],t) for t in ("LINE","BRANCH","INSTRUCTION")}
    whole={t:measure([report],t) for t in ("LINE","BRANCH","INSTRUCTION")}
    require(core["LINE"]["covered"]*100>=85*(core["LINE"]["covered"]+core["LINE"]["missed"]),"Core line coverage below 85%")
    require(core["BRANCH"]["covered"]*100>=75*(core["BRANCH"]["covered"]+core["BRANCH"]["missed"]),"Core branch coverage below 75%")
    out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
    # JUnit properties can expose host paths and environment. Preserve only case results.
    normalized=ET.Element("testsuite",{k:str(v) for k,v in numbers.items()})
    for c in cases:
        ET.SubElement(normalized,"testcase",{"classname":c.get("classname",""),"name":c.get("name",""),"time":c.get("time","0")})
    ET.ElementTree(normalized).write(out/"junit.xml",encoding="utf-8",xml_declaration=True)
    # JaCoCo records source filenames and counters, not local environment values.
    shutil.copyfile(coverage,out/"jacoco.xml")
    jar=cli/"causalqa-cli-0.1.0-SNAPSHOT.jar"
    summary={"status":"PASS","sourceCommit":commit,"profile":"full","tests":numbers,
             "algorithmicCore":core,"algorithmicCoreModules":list(CORE),"wholeApplication":whole,
             "coverageScope":"Aggregate Maven JUnit JVM; child fixture processes and separate native acceptance runs are not included.",
             "jarSha256":sha(jar),"junitSha256":sha(out/"junit.xml"),"coverageSha256":sha(out/"jacoco.xml")}
    (out/"summary.json").write_text(json.dumps(summary,indent=2)+"\n",encoding="utf-8",newline="\n")
    print("MAVEN FULL PASS",numbers["tests"],"core",core["LINE"]["percent"],core["BRANCH"]["percent"],flush=True)
if __name__=="__main__":main()
