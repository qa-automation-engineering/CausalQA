import React, {useEffect, useRef, useState} from 'react';

import {createRoot} from 'react-dom/client';



type Data=Record<string,any>;

const token=document.querySelector<HTMLMetaElement>('meta[name=session]')!.content;

async function api(path:string,body?:unknown):Promise<Data>{const r=await fetch(path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json','X-CausalQA-Session':token},body:JSON.stringify(body)});const d=await r.json();if(!r.ok)throw Error(d.error||`HTTP ${r.status}`);return d;}

const pretty=(value:unknown)=>JSON.stringify(value,null,2);

const fmt=(value:unknown)=>typeof value==='string'?value:JSON.stringify(value);

const tabs=[['dashboard','Dashboard'],['projects','Projects'],['environments','Environments'],['editor','Scenario & policy'],['rules','Comparison rules'],['execution','Execution'],['compare','Comparison'],['graph','Causal graph'],['invariants','Invariants'],['minimizer','Minimization'],['history','Run history'],['exports','Export reports'],['settings','Settings']];

function Heading({title,description,children}:{title:string,description:string,children?:React.ReactNode}){return <div className="heading"><div><div className="eyebrow">Release quality</div><h1>{title}</h1><p>{description}</p></div>{children}</div>;}

function Table({head,children,bodyId}:{head:string[],children:React.ReactNode,bodyId?:string}){return <div className="table-scroll"><table><thead><tr>{head.map(x=><th key={x}>{x}</th>)}</tr></thead><tbody id={bodyId}>{children}</tbody></table></div>;}

function App(){

 const [sourceMode,setSourceMode]=useState('fixture'),[ownedConfirm,setOwnedConfirm]=useState(false),[baselineDoc,setBaselineDoc]=useState(pretty({baseUri:'http://127.0.0.1:18791',version:'baseline'})),[candidateDoc,setCandidateDoc]=useState(pretty({baseUri:'http://127.0.0.1:18792',version:'candidate'}));

 const [tab,setTab]=useState('compare'),[fixture,setFixture]=useState('orders'),[journey,setJourney]=useState('standard'),[variant,setVariant]=useState('REFUND_SHORT'),[mode,setMode]=useState('SEQUENTIAL'),[seed,setSeed]=useState(42);

 const [variants,setVariants]=useState<string[]>([]),[scenario,setScenario]=useState(''),[policy,setPolicy]=useState(''),[status,setStatus]=useState('Loading available experiments | '),[validation,setValidation]=useState('');

 const [current,setCurrent]=useState<Data|null>(null),[busy,setBusy]=useState(false),[signature,setSignature]=useState(''),[minResult,setMinResult]=useState('Select an observed signature to minimize.'),[verifiedBundle,setVerifiedBundle]=useState('');

 const [runs,setRuns]=useState<Data[]>([]),[projects,setProjects]=useState<Data[]>([]),[jobs,setJobs]=useState<Data[]>([]),[job,setJob]=useState<Data|null>(null),[name,setName]=useState(''),[projectStatus,setProjectStatus]=useState('');

 const [allowed,setAllowed]=useState(false),[query,setQuery]=useState(''),[rowLimit,setRowLimit]=useState(100);

 const [seedDraft,setSeedDraft]=useState('42'),[planReady,setPlanReady]=useState(false),[loadingPlan,setLoadingPlan]=useState(false);
 const [rowLimitDraft,setRowLimitDraft]=useState('100'),[preferencesStatus,setPreferencesStatus]=useState('');
 const planGeneration=useRef(0);
 const seedValid=seedDraft.trim()!==''&&Number.isSafeInteger(Number(seedDraft))&&Number(seedDraft)>=0&&Number(seedDraft)<=1000000000;
 const activeQuery=query.trim();
 const c=current?.comparison;

 function payload(){return{scenario,policy};}
 function clearComparison(){setStatus('No current comparison. Run the selected configuration to obtain a decision.');setCurrent(null);setSignature('');setVerifiedBundle('');setMinResult('Select an observed signature to minimize.');}
 function editScenario(text:string){setScenario(text);clearComparison();setValidation('');try{const doc=JSON.parse(text);if(Number.isSafeInteger(doc.seed)&&doc.seed>=0&&doc.seed<=1000000000){setSeed(doc.seed);setSeedDraft(String(doc.seed));setPlanReady(true);}else setPlanReady(false);}catch{setPlanReady(false);}}
 function editPolicy(text:string){setPolicy(text);clearComparison();setValidation('');}
 function preferences(limit:number,search:string){localStorage.setItem('causalqa-preferences',JSON.stringify({rowLimit:limit,query:search}));}
 function filter(value:string){setQuery(value);preferences(rowLimit,value);}
 function applyRowLimit(){const n=Number(rowLimitDraft);if(rowLimitDraft.trim()!==''&&Number.isInteger(n)&&n>=20&&n<=500){setRowLimit(n);setRowLimitDraft(String(n));preferences(n,query);setPreferencesStatus('Display preference saved.');}else{setRowLimitDraft(String(rowLimit));setPreferencesStatus('Enter a whole number from 20 to 500. The previous row limit is kept.');}}

 function render(d:Data){setCurrent(d);setSignature(d.comparison.signatures[0]||'');setMinResult('Select an observed signature to minimize.');setVerifiedBundle('');}

 async function refresh(){const d=await api('/api/history');setRuns(d.runs);}

 async function refreshProjects(){const d=await api('/api/projects');setProjects(d.projects);}

 async function refreshJobs(){const d=await api('/api/jobs');setJobs(d.jobs);}

 async function plan(f=fixture,j=journey,s=Number(seedDraft)){
  const generation=++planGeneration.current;setPlanReady(false);clearComparison();
  if(!seedValid||!Number.isSafeInteger(s)||s<0||s>1000000000)throw Error('Enter a whole seed from 0 to 1000000000.');
  setLoadingPlan(true);setStatus('Loading selected plan...');
  try{const d=await api('/api/plan',{fixture:f,journey:j,seed:s});if(generation!==planGeneration.current)return;setScenario(d.scenarioText??pretty(d.scenario));setPolicy(d.policyText??pretty(d.policy));setSeed(s);setSeedDraft(String(s));setPlanReady(true);setValidation('');setStatus(`${d.scenario.steps.length} steps  |  ${d.policy.invariants.length} invariants  |  ready`);}finally{if(generation===planGeneration.current)setLoadingPlan(false);}
 }

 function failure(e:unknown){setStatus(e instanceof Error?e.message:String(e));}

 async function waitJob(id:string){for(;;){const d=await api('/api/jobs/'+id);setJob(d);if(!['QUEUED','RUNNING','CANCELLING'].includes(d.status)){if(d.status==='COMPLETED'&&d.result)render(d.result);if(d.status==='COMPLETED')setStatus(`Comparison saved  |  ${d.result.baselineOutcome} / ${d.result.candidateOutcome}`);else setStatus(d.detail);await refresh();await refreshJobs();return;}await new Promise(r=>setTimeout(r,300));}}

 async function run(){if(busy||loadingPlan||!planReady)return;setBusy(true);clearComparison();setStatus('Executing baseline and candidate in isolated environments | ');try{const d=sourceMode==='http'?await api('/api/workflow/jobs',{...payload(),baseline:baselineDoc,candidate:candidateDoc,confirm:ownedConfirm?'owned-test-lab':''}):await api('/api/jobs',{...payload(),variant,environmentMode:mode});setJob(d);localStorage.setItem('causalqa-job',d.id);await waitJob(d.id);}catch(e){failure(e);}finally{setBusy(false);}}

 async function cancel(){if(!job)return;try{const d=await api('/api/jobs/'+job.id+'/cancel',{});setJob(d);}catch(e){failure(e);}}

 async function validate(){try{const d=await api(JSON.parse(scenario).schemaVersion===2?'/api/workflow/validate':'/api/validate',payload());setPlanReady(true);setValidation(`Valid  |  ${d.steps} compiled steps  |  ${d.scenarioDigest.slice(0,12)}`);}catch(e){setValidation(e instanceof Error?e.message:String(e));}}

 async function minimize(){if(!current||busy)return;setBusy(true);setMinResult('Reproducing the selected signature and testing dependency-closed reductions | ');try{const d=await api(current.workflow?'/api/workflow/minimize':'/api/minimize',current.workflow?{id:current.id,signature,baseline:baselineDoc,candidate:candidateDoc,confirm:ownedConfirm?'owned-test-lab':''}:{id:current.id,signature});const m=d.minimization;setMinResult(`${m.originalSteps}  |  ${m.reducedSteps} steps  |  ${m.attempts.length} trials  |  ${d.verifiedSignature?'fresh reproduction verified':'reproduction not confirmed'}`);setVerifiedBundle(d.verifiedBundle||'');await refresh();}catch(e){setMinResult(e instanceof Error?e.message:String(e));}finally{setBusy(false);}}

 async function save(){try{const d=await api('/api/projects',{name,...payload()});setProjectStatus('Saved '+d.name);await refreshProjects();}catch(e){setProjectStatus(e instanceof Error?e.message:String(e));}}

 async function openProject(id:string){try{const d=await api('/api/projects/'+id);setScenario(d.scenarioText??pretty(d.scenario));setPolicy(d.policyText??pretty(d.policy));clearComparison();setSeed(d.scenario.seed);setSeedDraft(String(d.scenario.seed));setPlanReady(true);if(d.scenario.schemaVersion===2){setSourceMode('http');setOwnedConfirm(false);}else{setSourceMode('fixture');if(d.scenario.fixture!=='recorded')setFixture(d.scenario.fixture);}setJourney(d.scenario.name==='subscriptionflow-lifecycle'?'lifecycle':'standard');setValidation('Loaded verified project: '+d.name);setTab('editor');}catch(e){failure(e);}}

 async function inspect(id:string){try{render(await api('/api/result/'+id));setStatus('Viewing a saved comparison. Run comparison uses the current settings.');setTab('compare');}catch(e){failure(e);}}

 useEffect(()=>{(async()=>{try{const m=await api('/api/metadata');setVariants(m.variants);await plan();await refresh();await refreshProjects();await refreshJobs();try{const preferences=JSON.parse(localStorage.getItem('causalqa-preferences')||'{}');if(Number.isInteger(preferences.rowLimit)&&preferences.rowLimit>=20&&preferences.rowLimit<=500){setRowLimit(preferences.rowLimit);setRowLimitDraft(String(preferences.rowLimit));}if(typeof preferences.query==='string'&&preferences.query.length<=200)setQuery(preferences.query);}catch{}const last=localStorage.getItem('causalqa-job');if(last){try{const d=await api('/api/jobs/'+last);setJob(d);if(['QUEUED','RUNNING','CANCELLING'].includes(d.status)){setBusy(true);await waitJob(last);setBusy(false);}}catch{}}}catch(e){failure(e);}})();},[]);

 useEffect(()=>{if(tab==='history'||tab==='dashboard')refresh().catch(failure);if(tab==='projects')refreshProjects().catch(failure);if(tab==='execution')refreshJobs().catch(failure);},[tab]);

 const matches=(value:unknown)=>fmt(value)?.toLowerCase().includes(activeQuery.toLowerCase());

 const findings=c?c.findings.filter((f:Data)=>(allowed||!f.difference.allowed)&&matches(f.observation+f.difference.path)).slice(0,rowLimit):[];

 const canMinimize=!!c&&c.status==='REGRESSION'&&(current?.scenario.fixture!=='recorded'||!!current?.workflow)&&!!signature&&!busy;

 const comparisonMetrics=<div className="metrics"><article><span>Decision</span><strong id="decision" className={c?(c.releaseAllowed?'pass':'fail'):''}>{c?.status||'Not run'}</strong><span id="releaseDecision">{c?(c.releaseAllowed?'Release allowed':'Release blocked'):'Awaiting comparison'}</span></article><article><span>Unapproved differences</span><strong id="diffCount">{c?c.findings.filter((f:Data)=>!f.difference.allowed).length:'—'}</strong></article><article><span>Failed invariants</span><strong id="invariantCount">{c?c.candidateChecks.filter((x:Data)=>x.verdict==='FAIL').length:'—'}</strong></article><article><span>Evidence</span><strong id="complete">{c?(c.complete?'Complete':'Incomplete'):'—'}</strong></article></div>;

 function invariantRows(){const baseline=new Map(c?.baselineChecks.map((x:Data)=>[x.id,x.verdict]));return c?.candidateChecks.filter((x:Data)=>matches(x.id)).slice(0,rowLimit).map((x:Data)=><tr key={x.id}><td>{x.id}</td><td className="base">{String(baseline.get(x.id)||'UNKNOWN')}</td><td className={'cand '+(x.verdict==='PASS'?'pass':'fail')}>{x.verdict}</td></tr>);}

 function exportLinks(ids=false){return current?<div id={ids?'exports':undefined} className="export-links"><span>Export verified report</span>{[['json','JSON','exportJson'],['csv','CSV','exportCsv'],['junit','JUnit XML','exportJunit'],['html','HTML','exportHtml']].map(([format,label,id])=><a key={format} id={ids?id:undefined} href={'/export/'+current.id+'/'+format}>{label}</a>)}</div>:<p>Select a saved comparison.</p>;}

 function minimizerControls(ids=false){return <><div className="row"><select id={ids?'signature':undefined} aria-label="Observed regression signature" value={signature} onChange={e=>setSignature(e.target.value)}>{c?.signatures.map((s:string)=><option key={s}>{s}</option>)}</select><button id={ids?'minimize':undefined} disabled={!canMinimize} onClick={minimize}>Minimize</button></div><p className="muted" id={ids?'minimizeResult':undefined}>{minResult}{verifiedBundle&&<a href={'/report/'+verifiedBundle}> Open reduced-run evidence</a>}</p></>;}

 const config=<div className="panel config"><label>Fixture<select id="fixture" value={fixture} disabled={busy} onChange={e=>{setFixture(e.target.value);setJourney('standard');plan(e.target.value,'standard').catch(failure);}}><option value="orders">Commerce / orders</option><option value="subscriptions">Subscriptions / billing</option></select></label><label>Journey<select id="journey" value={journey} disabled={busy} onChange={e=>{const f=e.target.value==='lifecycle'?'subscriptions':fixture;setJourney(e.target.value);setFixture(f);plan(f,e.target.value).catch(failure);}}><option value="standard">Standard</option><option value="lifecycle">Subscription lifecycle</option></select></label><label>Candidate<select id="variant" value={variant} disabled={busy} onChange={e=>{setVariant(e.target.value);clearComparison();}}>{variants.map(v=><option key={v} value={v}>{v==='CLEAN'?'Clean control':v==='REFUND_SHORT'?'Refund short (defect)':v.toLowerCase().replaceAll('_',' ')}</option>)}</select></label><label>Seed<input id="seed" type="number" min="0" max="1000000000" disabled={busy||loadingPlan} value={seedDraft} onChange={e=>{setSeedDraft(e.target.value);setPlanReady(false);clearComparison();setStatus('Seed changed. Select Load plan to apply it.');}}/></label><label>Environment mode<select id="mode" value={mode} disabled={busy} onChange={e=>{setMode(e.target.value);clearComparison();}}><option>SEQUENTIAL</option><option>PARALLEL</option></select></label><button id="loadPlan" disabled={busy||loadingPlan||!seedValid} onClick={()=>plan().catch(failure)}>Load plan</button></div>;

 return <><header><div className="brand"><div className="symbol" aria-hidden="true">CQ</div><div><b>CausalQA</b><span>Regression intelligence</span></div></div><div className="tag">Local workspace</div></header><div className="shell"><aside><nav>{tabs.map(([id,label])=><button key={id} data-tab={id} className={tab===id?'active':''} onClick={()=>setTab(id)}>{label}</button>)}</nav></aside><main>{activeQuery&&<div className="filter-note" role="status"><span>Search filter: <strong>{activeQuery}</strong>. Results in this workspace are filtered.</span><button onClick={()=>filter('')}>Clear search</button></div>}

 <section id="dashboard" className="view" hidden={tab!=='dashboard'}><Heading title="Release overview" description="Verified saved comparisons and current execution."/><div className="metrics"><article><span>Comparisons</span><strong>{runs.length}</strong></article><article><span>Permitted</span><strong className="pass">{runs.filter(x=>['PASS','EXPECTED_CHANGE'].includes(x.status)).length}</strong></article><article><span>Regressions</span><strong className="fail">{runs.filter(x=>x.status==='REGRESSION').length}</strong></article><article><span>Execution</span><strong>{job?.status||'Idle'}</strong></article></div><button onClick={()=>setTab('compare')}>Start a comparison</button></section>

 <section id="compare" className="view" hidden={tab!=='compare'}><Heading title="Compare backend behavior" description="Execute the same business journey against baseline and candidate."><button className="primary" id="run" disabled={busy||loadingPlan||!planReady||(sourceMode==='http'&&!ownedConfirm)} onClick={run}>Run comparison</button></Heading>{sourceMode==='fixture'&&<div className="demo-note"><b>Included example</b><span>Refund short deliberately returns too little money. Run it to see a blocked release; choose Clean control for a permitted comparison.</span><a href="/quickstart" target="_blank" rel="noreferrer">Quick start</a></div>}{sourceMode==='fixture'?config:<section className="panel"><b>User workflow</b><p>Baseline and candidate use the explicit local connections configured in Environments.</p><button onClick={()=>setTab('environments')}>Configure environments</button>{!ownedConfirm&&<p>Confirm that both environments belong to your test lab before running.</p>}</section>}<p id="status" role="status" className="muted">{status}</p>{!planReady&&!busy&&!loadingPlan&&<p className="input-hint">Apply the seed with Load plan, or validate the edited scenario before running.</p>}{comparisonMetrics}<section className="panel"><div className="row"><h2>First observed divergence</h2><a id="report" className="action" hidden={!current} href={current?'/report/'+current.id:undefined}>Open offline report</a></div><div id="frontier" className="muted">{c?(c.graph.frontier.length?c.graph.frontier.join('  |  '):'No proven divergent frontier'):'Run a comparison to see its evidence.'}</div><p className="muted small">The frontier is based on explicit dependencies, not a proven root cause.</p>{exportLinks(true)}</section><section className="panel"><div className="row"><h2>Behavior differences</h2><label className="inline"><input id="allowed" type="checkbox" checked={allowed} onChange={e=>setAllowed(e.target.checked)}/> Show permitted changes</label></div><Table head={['Observation / path','Baseline','Candidate','Result']}><React.Fragment>{findings.map((f:Data,i:number)=><tr key={i}><td>{f.observation+f.difference.path}</td><td className="base">{f.difference.baselinePresent?(f.difference.baselineText??fmt(f.difference.baseline)):'(absent)'}</td><td className="cand">{f.difference.candidatePresent?(f.difference.candidateText??fmt(f.difference.candidate)):'(absent)'}</td><td className={f.difference.allowed?'pass':'fail'}>{f.difference.allowed?'Allowed':f.difference.type}</td></tr>)}{!findings.length&&<tr><td colSpan={4}>{!c?'No comparison yet. Run the included example or inspect a saved run.':activeQuery?'No differences match the search filter. Clear search to see all findings.':allowed?'No differences.':'No unapproved differences.'}</td></tr>}</React.Fragment></Table></section><section className="panel"><h2>Business invariants</h2><Table head={['Invariant','Baseline','Candidate']} bodyId="invariantRows">{invariantRows()}</Table></section><section className="panel"><h2>Minimize a reproduced regression</h2>{minimizerControls(true)}</section></section>

 <section id="editor" className="view" hidden={tab!=='editor'}><Heading title="Scenario and policy" description="Typed operations, dependencies, exact comparison rules and explicit invariants."><button id="validate" className="primary" disabled={busy||loadingPlan} onClick={validate}>Validate</button></Heading><div className="editor-grid"><label className="panel">Scenario JSON<textarea id="scenario" spellCheck={false} value={scenario} disabled={busy||loadingPlan} onChange={e=>editScenario(e.target.value)}/></label><label className="panel">Comparison policy<textarea id="policy" spellCheck={false} value={policy} disabled={busy||loadingPlan} onChange={e=>editPolicy(e.target.value)}/></label></div><p id="validation" role="status">{validation}</p></section>

 <section id="rules" className="view" hidden={tab!=='rules'}><Heading title="Comparison rules" description="Normalization and business invariants apply only to the explicitly selected observations."/><label className="panel">Policy JSON<textarea spellCheck={false} value={policy} disabled={busy||loadingPlan} onChange={e=>editPolicy(e.target.value)}/></label><button disabled={busy} onClick={validate}>Validate policy</button><p>{validation}</p></section>

 <section id="graph" className="view" hidden={tab!=='graph'}><Heading title="Causal graph" description="Explicit observation parents and the first divergent frontier."/><section className="panel"><div id="graphLegend" className="muted">{c?`${c.graph.order.length} observed nodes  |  ${c.graph.edges.length} explicit edges  |  ${c.graph.complete?'complete':'incomplete'}`:'No run selected.'}</div><div id="graphBody" className="graph">{c?.graph.order.filter(matches).slice(0,rowLimit).map((id:string)=><div key={id} className={'graph-node'+(c.graph.frontier.includes(id)?' divergent':'')}><strong>{id}</strong><span>{c.graph.edges.filter((e:Data)=>e.to===id).map((e:Data)=>e.from).join('  |  ')||'Root observation'}</span></div>)}</div></section><section id="tracePanel" className="panel" hidden={!current?.traceEvidence?.baseline}><h2>Exported trace relationships</h2><div id="traceBody" className="trace-grid">{['baseline','candidate'].map(side=><div key={side}><h3>{side}</h3>{Object.entries(current?.traceEvidence?.[side]||{}).map(([step,value])=><pre key={step}>{step+'\n'+pretty(value)}</pre>)}</div>)}</div></section></section>

 <section id="invariants" className="view" hidden={tab!=='invariants'}><Heading title="Business invariants" description="Explicit financial, state and cross-source checks."/><section className="panel"><Table head={['Invariant','Baseline','Candidate']}>{invariantRows()}</Table></section></section>

 <section id="minimizer" className="view" hidden={tab!=='minimizer'}><Heading title="Failure minimization" description="Dependency-closed reductions preserve an observed signature and are verified by a fresh replay."/><section className="panel">{minimizerControls()}</section></section>

 <section id="history" className="view" hidden={tab!=='history'}><Heading title="Run history" description="Saved comparison bundles are checked and recomputed before use."><button id="refresh" onClick={()=>refresh().catch(failure)}>Refresh</button></Heading><section className="panel"><table><thead><tr><th>Fixture</th><th>Candidate</th><th>Decision</th><th>Evidence</th></tr></thead><tbody id="historyRows">{runs.filter(matches).slice(0,rowLimit).map(r=><tr key={r.id}><td>{r.fixture}</td><td>{r.candidate}</td><td className={['PASS','EXPECTED_CHANGE'].includes(r.status)?'pass':'fail'}>{r.status}</td><td><button disabled={r.status==='INVALID_EVIDENCE'} onClick={()=>inspect(r.id)}>Inspect</button></td></tr>)}</tbody></table></section></section>

 <section id="projects" className="view" hidden={tab!=='projects'}><Heading title="Projects" description="Save validated scenario and policy snapshots and reopen them for editing."/><div className="panel config"><label>Project name<input id="projectName" value={name} onChange={e=>setName(e.target.value)} maxLength={80}/></label><button id="saveProject" disabled={busy} onClick={save}>Save current plan</button><button id="refreshProjects" onClick={()=>refreshProjects().catch(failure)}>Refresh</button></div><p id="projectStatus" role="status">{projectStatus}</p><section className="panel"><table><thead><tr><th>Project</th><th>Fixture</th><th>Open</th></tr></thead><tbody id="projectRows">{projects.filter(matches).map(p=><tr key={p.id}><td>{p.name}</td><td>{p.fixture||'Invalid'}</td><td><button disabled={!p.valid||busy||loadingPlan} onClick={()=>openProject(p.id)}>Open</button></td></tr>)}</tbody></table></section></section>

 <section id="environments" className="view" hidden={tab!=='environments'}><Heading title="Environment configuration" description="Choose isolated demonstrations or two explicitly owned local HTTP applications."/><section className="panel"><label>Execution source<select id="executionSource" value={sourceMode} disabled={busy} onChange={e=>{setSourceMode(e.target.value);setOwnedConfirm(false);clearComparison();setPlanReady(false);if(e.target.value==='fixture')plan().catch(failure);}}><option value="fixture">Built-in isolated environments</option><option value="http">User workflow</option></select></label>{sourceMode==='fixture'?<><p>Baseline: CLEAN  |  Candidate: {variant}  |  {mode}  |  Seed: {seed}</p><button onClick={()=>setTab('compare')}>Edit environment selection</button></>:<><div className="editor-grid"><label>Baseline environment<textarea id="baselineEnvironment" value={baselineDoc} disabled={busy} spellCheck={false} onChange={e=>{setBaselineDoc(e.target.value);setOwnedConfirm(false);clearComparison();}}/></label><label>Candidate environment<textarea id="candidateEnvironment" value={candidateDoc} disabled={busy} spellCheck={false} onChange={e=>{setCandidateDoc(e.target.value);setOwnedConfirm(false);clearComparison();}}/></label></div><label className="inline"><input id="ownedConfirm" type="checkbox" checked={ownedConfirm} onChange={e=>setOwnedConfirm(e.target.checked)}/> Both addresses belong to my isolated test lab; this workflow may change their synthetic data.</label><button disabled={busy} onClick={()=>{clearComparison();setPlanReady(true);setValidation('');setScenario(pretty({schemaVersion:2,name:'refund-workflow',seed:42,steps:[{id:'create',component:'orders',depends:[],method:'POST',path:'/orders',body:{units:1,price:1000},capture:{id:{path:'/body/id',type:'STRING'}},cleanup:{method:'DELETE',path:'/orders/{create.id}'}},{id:'read',component:'ledger',depends:['create'],method:'GET',path:'/orders/{create.id}'}]}));setPolicy(pretty({schemaVersion:1,normalization:{},invariants:[]}));setTab('editor');}}>Load HTTP workflow example</button></>}</section></section>

 <section id="execution" className="view" hidden={tab!=='execution'}><Heading title="Execution monitor" description="Background execution retains its status across page reloads and server restarts."/><section className="panel"><h2>{job?.status||'Idle'}</h2><p>{job?.detail||'No execution selected.'}</p><button disabled={!busy||!job} onClick={cancel}>Cancel execution</button></section><section className="panel"><Table head={['Started','State','Detail']}>{jobs.map(j=><tr key={j.id}><td>{j.created}</td><td>{j.status}</td><td>{j.detail}</td></tr>)}</Table></section></section>

 <section id="export-view" className="view" hidden={tab!=='exports'}><Heading title="Export reports" description="Self-contained, verified evidence in HTML, JSON, CSV and JUnit XML."/><section className="panel">{exportLinks()}</section></section>

 <section id="settings" className="view" hidden={tab!=='settings'}><Heading title="Workspace settings" description="Filter observations and saved results. Display preferences are saved in this browser."/><section className="panel"><label>Search observations and saved results<input aria-label="Search" maxLength={200} value={query} onChange={e=>filter(e.target.value)}/></label><label>Maximum displayed rows<input type="number" min={20} max={500} value={rowLimitDraft} onChange={e=>setRowLimitDraft(e.target.value)} onBlur={applyRowLimit}/></label><p role="status">{preferencesStatus}</p><p>Current comparison evidence is available without the tested services running.</p></section></section>

 </main></div></>;

}

createRoot(document.getElementById('root')!).render(<App/>);