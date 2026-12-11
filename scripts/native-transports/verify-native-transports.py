#!/usr/bin/env python3
"""Launch a dedicated KRaft broker and disposable PostgreSQL cluster; never touch existing services."""
import argparse, os, socket, subprocess, tempfile, time, sys, json, shutil
from pathlib import Path
p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--broker-libs',type=Path,required=True)
p.add_argument('--postgres-bin',type=Path,required=True)
p.add_argument('--jdbc-jar',type=Path,required=True)
p.add_argument('--native-jar',type=Path,required=True)
p.add_argument('--orderflow-source',type=Path,required=True)
p.add_argument('--out',type=Path,required=True)
a=p.parse_args()
root=Path(__file__).resolve().parents[2]
out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
def port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0));return sock.getsockname()[1]
broker_port=port();controller_port=port()
if broker_port==controller_port:raise RuntimeError('Port allocation collision')
cluster=Path(tempfile.mkdtemp(prefix='broker-',dir=out))
config=cluster/'server.properties'
config.write_text('\n'.join([
    'process.roles=broker,controller','node.id=1',
    f'controller.quorum.voters=1@127.0.0.1:{controller_port}',
    f'listeners=PLAINTEXT://127.0.0.1:{broker_port},CONTROLLER://127.0.0.1:{controller_port}',
    f'advertised.listeners=PLAINTEXT://127.0.0.1:{broker_port}',
    'listener.security.protocol.map=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT',
    'controller.listener.names=CONTROLLER','inter.broker.listener.name=PLAINTEXT',
    f'log.dirs={(cluster/"data").as_posix()}',
    'num.network.threads=2','num.io.threads=4','num.partitions=3','offsets.topic.replication.factor=1',
    'transaction.state.log.replication.factor=1','transaction.state.log.min.isr=1','group.initial.rebalance.delay.ms=0',
    'auto.create.topics.enable=false','log.retention.hours=1','log.segment.bytes=16777216'
])+'\n',encoding='utf-8')
cp=str(a.broker_libs.resolve()/'*')
base=[str(java),'-Xms128m','-Xmx384m','-cp',cp]
proc=None;success=False
try:
    cluster_id=subprocess.check_output([*base,'kafka.tools.StorageTool','random-uuid'],text=True,encoding='utf-8',errors='replace',timeout=30).strip().splitlines()[-1]
    with (out/'broker-format.log').open('w',encoding='utf-8') as log:
        subprocess.run([*base,'kafka.tools.StorageTool','format','-t',cluster_id,'-c',str(config)],stdout=log,stderr=subprocess.STDOUT,check=True,timeout=60)
    with (out/'broker.log').open('w',encoding='utf-8') as log:
        proc=subprocess.Popen([*base,'kafka.Kafka',str(config)],stdout=log,stderr=subprocess.STDOUT)
        deadline=time.monotonic()+80
        while time.monotonic()<deadline:
            if proc.poll() is not None:raise RuntimeError('Dedicated broker stopped before readiness')
            try:
                with socket.create_connection(('127.0.0.1',broker_port),timeout=1):break
            except OSError:time.sleep(.4)
        else:raise RuntimeError('Dedicated broker readiness timeout')
        print('Dedicated Kafka broker is listening',flush=True)
        cmd=[sys.executable,str(root/'scripts/native-postgres/verify-native-postgres.py'),
             '--postgres-bin',str(a.postgres_bin),'--jdbc-jar',str(a.jdbc_jar),
             '--collector',str(root/'causalqa-observation/src/main/java/io/causalqa/observation/PostgresOrderFlow.java'),
             '--test-source',str(root/'scripts/native-postgres/NativePgVerification.java'),
             '--orderflow-source',str(a.orderflow_source),'--out',str(out/'postgres'),
             '--native-jar',str(a.native_jar.resolve()),'--native-test-source',str(root/'scripts/native-transports/NativeTransportVerification.java'),
             '--kafka-port',str(broker_port)]
        subprocess.run(cmd,check=True,timeout=240)
        report=json.loads((out/'postgres/native-transports/results.json').read_text(encoding='utf-8'))
        assert report['status']=='PASS'
        success=True
finally:
    if proc is not None:
        if proc.poll() is None:
            proc.terminate()
            try:proc.wait(timeout=30)
            except subprocess.TimeoutExpired:proc.kill();proc.wait(timeout=10)
        if proc.poll() is None:raise RuntimeError('Dedicated broker cleanup failed')
    shutil.rmtree(cluster)
if success:
    (out/'summary.json').write_text(json.dumps({'status':'PASS','checks':len(report['checks']),'cleanup':'PASS','kafkaVersion':'3.9.2','scope':report['scope']},indent=2)+'\n',encoding='utf-8')
    print('REAL TRANSPORT ACCEPTANCE PASS',len(report['checks']),flush=True)
