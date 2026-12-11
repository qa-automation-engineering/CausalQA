#!/usr/bin/env python3
"""Offline JDK 21 build. Compile real Maven source modules separately, then package the runtime."""
from pathlib import Path
import hashlib, json, os, shutil, subprocess, sys, tempfile
import xml.etree.ElementTree as ET

ROOT=Path(__file__).resolve().parents[1]
BUILD=ROOT/'build'
NS={'m':'http://maven.apache.org/POM/4.0.0'}

def tool(name):
    home=os.environ.get('JAVA_HOME')
    path=Path(home)/'bin'/(name+'.exe' if os.name=='nt' else name) if home else shutil.which(name)
    if not path or not Path(path).is_file():raise RuntimeError('JDK 21 is required: '+name)
    return str(path)

def call(args, **kw):
    subprocess.run([str(x) for x in args],check=True,cwd=ROOT,**kw)

def fingerprint():
    sources=[ROOT/'pom.xml']
    for module in sorted(ROOT.glob('causalqa-*')):
        if module.is_dir():sources.extend([module/'pom.xml',*sorted(p for p in (module/'src').rglob('*') if p.is_file())])
    sources.extend([ROOT/'scripts/build.py',ROOT/'scripts/verify.py',ROOT/'scripts/benchmark.py'])
    h=hashlib.sha256()
    for p in sorted(set(sources)):
        h.update(p.relative_to(ROOT).as_posix().encode());h.update(b'\0');h.update(p.read_bytes());h.update(b'\0')
    return h.hexdigest()

def compile_sources(files,dest,classpath):
    dest.mkdir(parents=True,exist_ok=True)
    if not files:return
    args=['--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-d',str(dest)]
    if classpath:args.extend(['-classpath',os.pathsep.join(map(str,classpath))])
    args.extend(map(str,files))
    with tempfile.NamedTemporaryFile(mode='w',encoding='utf-8',delete=False) as f:
        path=Path(f.name)
        for a in args:f.write('"'+a.replace('\\','\\\\').replace('"','\\"')+'"\n')
    try:call([tool('javac'),'@'+str(path)])
    finally:path.unlink(missing_ok=True)

def build():
    version=subprocess.check_output([tool('javac'),'-version'],stderr=subprocess.STDOUT,text=True)
    if not version.startswith('javac 21'):raise RuntimeError('Select JDK 21, got '+version.strip())
    if BUILD.exists():
        if BUILD.is_symlink():raise RuntimeError('Build path must not be a symlink')
        shutil.rmtree(BUILD)
    BUILD.mkdir();root_tree=ET.parse(ROOT/'pom.xml')
    module_names=[el.text for el in root_tree.findall('m:modules/m:module',NS)]
    built={};records=[];classes=BUILD/'classes';classes.mkdir()
    for name in module_names:
        module=ROOT/name;tree=ET.parse(module/'pom.xml')
        deps=[d.find('m:artifactId',NS).text for d in tree.findall('m:dependencies/m:dependency',NS) if d.find('m:groupId',NS).text=='io.causalqa']
        if not set(deps)<=built.keys():raise RuntimeError('Unbuilt dependency for '+name)
        dest=BUILD/'modules'/name
        files=sorted(p for p in (module/'src/main/java').rglob('*.java') if 'nativeapi' not in p.parts)
        if not files:raise RuntimeError('Empty Java module: '+name)
        compile_sources(files,dest,[built[d] for d in built])
        resources=module/'src/main/resources'
        if resources.exists():shutil.copytree(resources,dest,dirs_exist_ok=True,ignore=shutil.ignore_patterns('io.causalqa.observation.NativeTransport','io.causalqa.server.HttpRuntimeFactory','io.causalqa.observation.WorkflowTransport'))
        built[name]=dest
        for f in dest.rglob('*'):
            if not f.is_file():continue
            target=classes/f.relative_to(dest)
            if target.exists():raise RuntimeError('Duplicate packaged file: '+str(f.relative_to(dest)))
            target.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(f,target)
        records.append({'module':name,'javaSources':len(files),'classFiles':len(list(dest.rglob('*.class'))),'status':'PASS'})
        print('COMPILED',name,flush=True)
    jar=BUILD/'causalqa.jar'
    call([tool('jar'),'--create','--file',jar,'--main-class','io.causalqa.cli.Main','-C',classes,'.'])
    tests=[p for p in (ROOT/'causalqa-cli/src/test/java').rglob('*.java') if p.name not in {'MavenVerificationTest.java','ProjectStoreTest.java','JobRegistryTest.java','HttpWorkflowTest.java','JsonContractTest.java','OpenApiContractTest.java'} and 'nativeapi' not in p.parts]
    compile_sources(sorted(tests),BUILD/'test-classes',[jar])
    (BUILD/'source-fingerprint.txt').write_text(fingerprint()+'\n')
    (BUILD/'build.json').write_text(json.dumps({'compiler':version.strip(),'modules':records,'sourceFingerprint':fingerprint(),'jarSha256':hashlib.sha256(jar.read_bytes()).hexdigest()},indent=2)+'\n')
    print('BUILD SUCCESS',len(records),'modules;',jar.name,jar.stat().st_size,'bytes',flush=True)

if __name__=='__main__':build()
