#!/usr/bin/env python3
"""Real PostgreSQL collector verification using a newly initialized disposable cluster."""
import argparse, hashlib, json, os, pathlib, secrets, socket, subprocess, tempfile, uuid, shutil
from pathlib import Path
p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--postgres-bin',type=Path,required=True)
p.add_argument('--jdbc-jar',type=Path,required=True)
p.add_argument('--collector',type=Path,required=True)
p.add_argument('--test-source',type=Path,required=True)
p.add_argument('--orderflow-source',type=Path,required=True)
p.add_argument('--out',type=Path,required=True)
p.add_argument('--native-jar',type=Path)
p.add_argument('--native-test-source',type=Path)
p.add_argument('--kafka-port',type=int)
a=p.parse_args()
if any(x is not None for x in (a.native_jar,a.native_test_source,a.kafka_port)) and not all(x is not None for x in (a.native_jar,a.native_test_source,a.kafka_port)):p.error('Native transport options must be supplied together')
out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
commit='34e256f0830dfabd531586fa3ba5e1fe5c1ced03'
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def call(args,**kw):
    return subprocess.run([str(x) for x in args],check=True,text=True,encoding='utf-8',errors='replace',timeout=90,**kw)
def pg(name):return a.postgres_bin/(name+('.exe' if os.name=='nt' else ''))
def java(name):
    home=os.environ.get('JAVA_HOME')
    return Path(home)/'bin'/(name+('.exe' if os.name=='nt' else '')) if home else name
owner='causalqa_owner';pw=secrets.token_hex(24);readpw=secrets.token_hex(24)
env=os.environ.copy();env['PGPASSWORD']=pw;env['CAUSALQA_NATIVE_READER_PASSWORD']=readpw
cluster=Path(tempfile.mkdtemp(prefix='causalqa-pg-',dir=out))
data=cluster/'data';started=False;ok=False;result=None
with socket.socket() as sock:
    sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
def sql(db,query):
    return call([pg('psql'),'-h','127.0.0.1','-p',port,'-U',owner,'-d',db,'-v','ON_ERROR_STOP=1','-X','-q'],input=query,capture_output=True,env=env)
def git(*args):
    return subprocess.check_output(['git',*args],cwd=a.orderflow_source)
try:
    classes=out/'classes';classes.mkdir()
    call([java('javac'),'--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-d',classes,a.collector,a.test_source],capture_output=True)
    pwdfile=cluster/'init-password';pwdfile.write_text(pw+'\n',encoding='ascii')
    call([pg('initdb'),'-D',data,'--username='+owner,'--pwfile='+str(pwdfile),'--auth=scram-sha-256','--encoding=UTF8','--locale=C'],capture_output=True)
    pwdfile.unlink()
    with (cluster/'pg-ctl-start.log').open('w',encoding='utf-8') as control_log:
        call([pg('pg_ctl'),'-D',data,'-l',cluster/'postgres.log','-o',f'-h 127.0.0.1 -p {port} -c shared_buffers=32MB -c max_connections=20','start','-w','-t','40'],stdout=control_log,stderr=subprocess.STDOUT)
    started=True
    print('Disposable PostgreSQL started on a separate loopback port',flush=True)
    ids=[str(uuid.uuid4()),str(uuid.uuid4())];migrations={}
    for service in ['order','inventory','payment','delivery','notification']:
        role=service+'_reader';db=service+'_db'
        sql('postgres',f"CREATE ROLE {role} LOGIN PASSWORD '{readpw}';\nCREATE DATABASE {db};\nREVOKE CONNECT ON DATABASE {db} FROM PUBLIC;\nGRANT CONNECT ON DATABASE {db} TO {role};")
        prefix=f'services/{service}-service/src/main/resources/db/migration'
        paths=git('ls-tree','-r','--name-only',commit,'--',prefix).decode().splitlines()
        assert len(paths)==3 and all(x.endswith('.sql') for x in paths)
        for path in sorted(paths):
            content=git('show',commit+':'+path);migrations[path]=hashlib.sha256(content).hexdigest();sql(db,content.decode())
        sql(db,f"REVOKE CREATE ON SCHEMA public FROM PUBLIC; GRANT USAGE ON SCHEMA public TO {role}; GRANT SELECT ON ALL TABLES IN SCHEMA public TO {role};")
        for i,ident in enumerate(ids):
            correlation=str(uuid.uuid4());amount=100
            if service=='order':
                values=f"'{ident}','fixture','key{i}','{'a'*64}','SKU-1',1,100,'{correlation}','CANCELLED','RELEASED','REFUNDED','CANCELLED',true,false,10"
                sql(db,'insert into orders(id,owner,idempotency_key,fingerprint,sku,quantity,unit_price,correlation_id,status,reservation,payment,delivery,cancellation_requested,business_failure,version) values('+values+');')
            elif service=='inventory':
                sql(db,f"insert into reservations(order_id,sku,quantity,status) values('{ident}','SKU-1',1,'RELEASED');")
            elif service=='payment':
                sql(db,f"insert into payments(order_id,requested,captured,refunded,status) values('{ident}',100,100,{100-i},'REFUNDED');")
            elif service=='delivery':
                sql(db,f"insert into deliveries(order_id,correlation_id,sku,quantity,amount,status) values('{ident}','{correlation}','SKU-1',1,100,'CANCELLED');")
            else:
                for typ in ['ORDER_STATUS_PAID','ORDER_STATUS_CANCELLED']:
                    sql(db,f"insert into notifications(event_id,order_id,correlation_id,event_type) values('{uuid.uuid4()}','{ident}','{correlation}','{typ}');")
    print('Applied all 15 exact-revision OrderFlow migrations',flush=True)
    r=call([java('java'),'-Xmx128m','-cp',os.pathsep.join([str(classes),str(a.jdbc_jar)]),'io.causalqa.verification.NativePgVerification',port,*ids],capture_output=True,env=env)
    result=json.loads(r.stdout);assert result['status']=='PASS'
    result.update({'collectorSha256':sha(a.collector),'testSourceSha256':sha(a.test_source),'jdbcJarSha256':sha(a.jdbc_jar),'orderflowCommit':commit,'migrationSha256':migrations,'scope':'Live PostgreSQL transport and exact OrderFlow migrations with two independently seeded synthetic aggregate records; not a replay of the full OrderFlow application.'})
    if a.native_jar is not None:
        call([java('javac'),'--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-cp',a.native_jar,'-d',classes,a.native_test_source],capture_output=True)
        native=call([java('java'),'-Xmx384m','-cp',os.pathsep.join([str(classes),str(a.native_jar)]),'io.causalqa.verification.NativeTransportVerification',a.kafka_port,port,*ids,out/'native-transports'],capture_output=True,env=env)
        print(native.stdout,flush=True)
    ok=True
finally:
    if data.exists():
        stop=subprocess.run([str(pg('pg_ctl')),'-D',str(data),'stop','-m','fast','-w','-t','40'],capture_output=True,text=True,encoding="utf-8",errors="replace",timeout=60)
        if stop.returncode!=0 and (data/'postmaster.pid').exists():raise RuntimeError('Disposable cluster cleanup not confirmed')
    shutil.rmtree(cluster)
if ok:
    result['cleanup']='PASS'
    (out/'native-postgres-results.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(result),flush=True)
