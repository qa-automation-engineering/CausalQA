#!/usr/bin/env python3
"""Verify the actual container web runtime and persisted evidence across restart."""
import argparse, hashlib, json, os, re, subprocess, time, urllib.request, uuid
from pathlib import Path
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--image',required=True);p.add_argument('--out',type=Path,required=True);a=p.parse_args()
out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
name='causalqa-web-'+uuid.uuid4().hex[:12];volume=name+'-data';origin='http://127.0.0.1:18780'
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}));token=''
def docker(*args):return subprocess.check_output(['docker',*args],text=True,encoding='utf-8',timeout=90).strip()
def request(path,body=None):
 data=None if body is None else json.dumps(body).encode()
 headers={} if body is None else {'Content-Type':'application/json','Origin':origin,'X-CausalQA-Session':token}
 with opener.open(urllib.request.Request(origin+path,data=data,headers=headers),timeout=10) as response:return response.read()
def ready():
 until=time.monotonic()+90
 while time.monotonic()<until:
  try:
   html=request('/').decode();match=re.search(r'name="session" content="([a-f0-9]+)"',html)
   if match:return match.group(1)
  except OSError:pass
  time.sleep(.5)
 raise RuntimeError('Container web readiness timed out')
created=False
try:
 docker('volume','create',volume);created=True
 docker('run','--detach','--name',name,'--publish','127.0.0.1:18780:18780','--volume',volume+':/data','--read-only','--memory','2g','--cpus','2','--pids-limit','256','--tmpfs','/tmp:rw,exec,nosuid,nodev,mode=1777',a.image,'serve','--store','/data/runs','--container','owned-local-lab')
 token=ready();docker('exec',name,'java','-Xmx64m','-jar','/opt/causalqa/causalqa.jar','health')
 plan=json.loads(request('/api/plan',{'fixture':'orders','journey':'standard','seed':42}))
 job=json.loads(request('/api/jobs',{'scenario':plan['scenario'],'policy':plan['policy'],'variant':'REFUND_SHORT','environmentMode':'SEQUENTIAL'}))
 until=time.monotonic()+120
 while time.monotonic()<until:
  state=json.loads(request('/api/jobs/'+job['id']))
  if state['status'] not in {'QUEUED','RUNNING','CANCELLING'}:break
  time.sleep(.3)
 assert state['status']=='COMPLETED',state
 result=state['result'];assert result['comparison']['status']=='REGRESSION' and result['comparison']['complete'] is True
 bundle=result['id'];assert request('/export/'+bundle+'/html').startswith(b'<!')
 before=json.loads(request('/api/history'));assert any(x['id']==bundle for x in before['runs'])
 docker('restart',name);token=ready()
 after=json.loads(request('/api/history'));assert any(x['id']==bundle and x['status']=='REGRESSION' for x in after['runs'])
 persisted=json.loads(request('/api/jobs/'+job['id']));assert persisted['status']=='COMPLETED' and persisted['result']['id']==bundle
 summary={'status':'PASS','sourceCommit':os.environ.get('GITHUB_SHA'),'checks':['real-web-runtime','health-probe','background-comparison','verified-regression','offline-export','sqlite-and-bundle-persistence-after-restart','durable-job-after-restart'],'bundle':bundle,'scope':'Owned disposable Docker container, loopback-published web application and synthetic fixture child JVMs'}
 (out/'summary.json').write_text(json.dumps(summary,indent=2)+'\n',encoding='utf-8');print('CONTAINER WEB PASS')
finally:
 subprocess.run(['docker','rm','--force',name],capture_output=True,timeout=30)
 if created:subprocess.run(['docker','volume','rm',volume],capture_output=True,timeout=30)
