#!/usr/bin/env python3
"""Preserve executed JUnit case results without host paths or JVM environment properties."""
from pathlib import Path
import argparse,hashlib,json,subprocess
import xml.etree.ElementTree as ET

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input',type=Path,required=True)
    parser.add_argument('--out',type=Path,required=True)
    parser.add_argument('--min-tests',type=int,required=True)
    args=parser.parse_args()
    root=ET.parse(args.input).getroot()
    numbers={key:int(root.get(key,'0')) for key in ('tests','failures','errors','skipped')}
    cases=root.findall('testcase')
    passed=numbers['tests']>=args.min_tests and len(cases)==numbers['tests'] and not any(numbers[key] for key in ('failures','errors','skipped')) and len({(c.get('classname'),c.get('name')) for c in cases})==len(cases)
    args.out.mkdir(parents=True,exist_ok=False)
    normalized=ET.Element('testsuite',{key:str(value) for key,value in numbers.items()})
    for case in cases:
        item=ET.SubElement(normalized,'testcase',{key:case.get(key,'') for key in ('classname','name','time')})
        for kind in ('failure','error','skipped'):
            child=case.find(kind)
            if child is not None:ET.SubElement(item,kind,{'type':child.get('type',kind)})
    ET.ElementTree(normalized).write(args.out/'junit.xml',encoding='utf-8',xml_declaration=True)
    revision=subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip()
    result={'status':'PASS' if passed else 'FAIL','sourceCommit':revision,'tests':numbers,'junitSha256':hashlib.sha256((args.out/'junit.xml').read_bytes()).hexdigest()}
    (args.out/'summary.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(result))
    if not passed:raise SystemExit(1)

if __name__=='__main__':main()
