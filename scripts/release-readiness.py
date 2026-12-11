#!/usr/bin/env python3
"""Require the merged source tree and every declared hosted acceptance gate before publishing."""
import json, os, subprocess, urllib.request
from pathlib import Path
repo=os.environ['GITHUB_REPOSITORY'];token=os.environ['GH_TOKEN']
def api(path):
 request=urllib.request.Request('https://api.github.com/repos/'+repo+'/'+path,headers={'Authorization':'Bearer '+token,'Accept':'application/vnd.github+json','X-GitHub-Api-Version':'2022-11-28'})
 with urllib.request.urlopen(request,timeout=30) as response:return json.load(response)
source=os.environ['GITHUB_SHA']
associated=api('commits/'+source+'/pulls')
merged=[pr for pr in associated if pr.get('merged_at') and pr.get('merge_commit_sha')==source and pr['base']['ref']=='main']
assert len(merged)==1,'Expected one merged source pull request for this publication commit'
pr=api('pulls/'+str(merged[0]['number']));assert pr['merged'] is True and pr['base']['ref']=='main'
head=pr['head']['sha'];local_tree=subprocess.check_output(['git','rev-parse','HEAD^{tree}'],text=True).strip();tested_tree=subprocess.check_output(['git','rev-parse',head+'^{tree}'],text=True).strip();assert local_tree==tested_tree,'Merged source differs from the accepted pull request'
required={'Verified portable distribution','Native user-workflow acceptance','Browser workspace acceptance','Three complete clean regressions','Live OrderFlow acceptance','SubscriptionFlow distributed acceptance','Pull request validation'}
runs=api('actions/runs?head_sha='+head+'&per_page=100')['workflow_runs'];latest={}
for run in sorted(runs,key=lambda r:r['id']):
 if run['event']=='pull_request' and run['name'] in required:latest[run['name']]=run
assert set(latest)==required,'Required acceptance run absent'
assert all(run['status']=='completed' and run['conclusion']=='success' for run in latest.values()),'A required acceptance run is incomplete or failed'
out=Path('verification-runs/release');out.mkdir(parents=True,exist_ok=False)
(out/'readiness.json').write_text(json.dumps({'status':'PASS','tree':local_tree,'acceptedHead':head,'publicationSource':source,'acceptedPullRequest':pr['number'],'gates':[{'name':name,'id':run['id'],'url':run['html_url'],'conclusion':run['conclusion']} for name,run in sorted(latest.items())]},indent=2)+'\n')
print('RELEASE READINESS PASS: seven hosted gates and exact source tree')
