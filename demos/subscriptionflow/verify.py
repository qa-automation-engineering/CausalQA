#!/usr/bin/env python3
"""Verify the independently deployed four-service SubscriptionFlow demo on a hosted CI worker."""
from pathlib import Path
import argparse, contextlib, hashlib, json, os, secrets, socket, subprocess, tempfile, time, urllib.request, uuid

ROLES=("subscription","billing","entitlement","notification")
PG_IMAGE="postgres:17.5@sha256:aadf2c0696f5ef357aa7a68da995137f0cf17bad0bf6e1f17de06ae5c769b302"
KAFKA_IMAGE="apache/kafka:4.1.1@sha256:0bc1bb2478f45b6cea78864df86acdc11e8df2c5172477819a4d12942cbe5d40"
REPO=Path(__file__).resolve().parents[2]

def write(path,value):
    path.write_text(json.dumps(value,indent=2,sort_keys=True)+"\n",encoding="utf-8")
def call(args,*,env=None,stdin=None,timeout=60,expected=0,secret_values=()):
    r=subprocess.run([str(x) for x in args],input=stdin,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                     text=True,encoding="utf-8",errors="replace",timeout=timeout)
    if r.returncode!=expected:
        detail=r.stdout[-4500:]
        for v in secret_values:detail=detail.replace(v,"[redacted]")
        raise RuntimeError(f"{Path(str(args[0])).name} exit {r.returncode}, expected {expected}\n{detail}")
    return r.stdout.strip()
def allocate(n):
    with contextlib.ExitStack() as stack:
        sockets=[stack.enter_context(socket.socket()) for _ in range(n)]
        for s in sockets:s.bind(("127.0.0.1",0))
        return [s.getsockname()[1] for s in sockets]
def check_health(processes,ports):
    end=time.monotonic()+80
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    while time.monotonic()<end:
        if any(p.poll() is not None for p in processes.values()):raise RuntimeError("Owned service exited before readiness")
        ready=[]
        for role,port in ports.items():
            try:
                with opener.open(f"http://127.0.0.1:{port}/health",timeout=1) as r:
                    data=json.load(r)
                    if r.status==200 and data=={"ready":True,"role":role}:ready.append(role)
            except (OSError,ValueError):pass
        if len(ready)==len(ports):return
        time.sleep(.5)
    raise RuntimeError("Four-service readiness deadline")
def live(root,cp,version,out,label,variant):
    lab=root/label;lab.mkdir()
    pg,kafka,*http=allocate(6)
    ports=dict(zip(ROLES,http,strict=True))
    project="causalqa-subflow-"+uuid.uuid4().hex[:12]
    admin=secrets.token_hex(24);reader=secrets.token_hex(24);token=secrets.token_hex(24)
    passwords={r:secrets.token_hex(24) for r in ROLES}
    redactions=[admin,reader,token,*passwords.values()]
    config={"services":{
        "postgres":{"image":PG_IMAGE,"environment":{"POSTGRES_USER":"subflow_admin","POSTGRES_PASSWORD":admin,
                     "POSTGRES_INITDB_ARGS":"--auth-host=scram-sha-256"},"ports":[f"127.0.0.1:{pg}:5432"],
                     "healthcheck":{"test":["CMD","pg_isready","-U","subflow_admin"],"interval":"2s","timeout":"3s","retries":30},
                     "volumes":["database:/var/lib/postgresql/data"],"mem_limit":"512m"},
        "kafka":{"image":KAFKA_IMAGE,"hostname":"kafka","environment":{"KAFKA_NODE_ID":"1","KAFKA_PROCESS_ROLES":"broker,controller",
                 "KAFKA_LISTENERS":f"PLAINTEXT://:9092,CONTROLLER://:9093,HOST://:{kafka}",
                 "KAFKA_ADVERTISED_LISTENERS":f"PLAINTEXT://kafka:9092,HOST://127.0.0.1:{kafka}",
                 "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP":"CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT,HOST:PLAINTEXT",
                 "KAFKA_CONTROLLER_LISTENER_NAMES":"CONTROLLER","KAFKA_CONTROLLER_QUORUM_VOTERS":"1@kafka:9093",
                 "KAFKA_INTER_BROKER_LISTENER_NAME":"PLAINTEXT","KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR":"1",
                 "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR":"1","KAFKA_TRANSACTION_STATE_LOG_MIN_ISR":"1",
                 "KAFKA_AUTO_CREATE_TOPICS_ENABLE":"false","KAFKA_LOG_DIRS":"/var/lib/kafka/data",
                 "KAFKA_HEAP_OPTS":"-Xms128m -Xmx384m","CLUSTER_ID":"MkU3OEVBNTcwNTJENDM2Qk"},
                 "ports":[f"127.0.0.1:{kafka}:{kafka}"],"volumes":["broker:/var/lib/kafka/data"],"mem_limit":"1000m"}
    },"volumes":{"database":{},"broker":{}}}
    cfg=lab/"compose.json";write(cfg,config);cfg.chmod(0o600)
    compose=["docker","compose","-p",project,"-f",cfg]
    env={k:v for k,v in os.environ.items() if not k.startswith("COMPOSE_")}
    processes={};logs={};started=time.monotonic();success=False
    def run(args,**kw):return call(args,env=env,secret_values=redactions,**kw)
    try:
        run([*compose,"up","-d","--wait","--wait-timeout","120"],timeout=240)
        sql=[]
        for role in ROLES:
            user="subflow_"+role;ro=user+"_reader"
            sql += [f"CREATE ROLE {user} LOGIN PASSWORD '{passwords[role]}';",
                    f"CREATE ROLE {ro} LOGIN PASSWORD '{reader}';",f"CREATE DATABASE {user} OWNER {user};",
                    f"REVOKE CONNECT ON DATABASE {user} FROM PUBLIC;",f"GRANT CONNECT ON DATABASE {user} TO {ro};"]
        run([*compose,"exec","-T","postgres","psql","-U","subflow_admin","-d","postgres","-X","-q","-v","ON_ERROR_STOP=1"],stdin="\n".join(sql)+"\n")
        for role in ROLES:
            user="subflow_"+role;ro=user+"_reader"
            run([*compose,"exec","-T","postgres","psql","-U","subflow_admin","-d",user,"-X","-q","-v","ON_ERROR_STOP=1"],
                stdin=f"REVOKE CREATE ON SCHEMA public FROM PUBLIC;\nGRANT USAGE ON SCHEMA public TO {ro};\nALTER DEFAULT PRIVILEGES FOR ROLE {user} IN SCHEMA public GRANT SELECT ON TABLES TO {ro};\n")
        deadline=time.monotonic()+80
        while True:
            result=subprocess.run([*map(str,compose),"exec","-T","kafka","/opt/kafka/bin/kafka-topics.sh","--bootstrap-server","kafka:9092","--list"],env=env,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=15)
            if result.returncode==0:break
            if time.monotonic()>=deadline:raise RuntimeError("Owned Kafka readiness deadline")
            time.sleep(.5)
        run([*compose,"exec","-T","kafka","/opt/kafka/bin/kafka-topics.sh","--bootstrap-server","kafka:9092","--create","--topic","subscriptionflow.lab.v1","--partitions","3","--replication-factor","1"],timeout=35)
        for role in ROLES:
            log=lab/(role+".log");logs[role]=log
            with log.open("wb") as stream:
                processes[role]=subprocess.Popen(["java","-Xms32m","-Xmx128m","-XX:MaxMetaspaceSize=128m","-cp",cp,
                    "io.causalqa.subscriptionflow.Service",role.upper(),str(ports[role]),str(pg),str(kafka)],
                    env=dict(env,SUBFLOW_DB_PASSWORD=passwords[role],SUBFLOW_TEST_TOKEN=token,
                             SUBFLOW_VARIANT=variant if role=="subscription" else "CLEAN"),stdout=stream,stderr=subprocess.STDOUT)
        check_health(processes,ports)
        text=call(["java","-Xmx256m","-cp",cp,"io.causalqa.subscriptionflow.Journey","capture",out/label,
                   version+":"+variant,pg,kafka,*http],env=dict(env,SUBFLOW_READER_PASSWORD=reader,SUBFLOW_TEST_TOKEN=token),
                   timeout=240,secret_values=redactions)
        print(text,flush=True)
        capture=json.loads((out/label/"run.json").read_text())
        assert capture["version"]==version+":"+variant and capture["outcome"]=="COMPLETE" and len(capture["observations"])==60
        if any(p.poll() is not None for p in processes.values()):raise RuntimeError("Owned service exited during replay")
        success=True
    except Exception:
        for role,path in logs.items():
            if path.exists():
                tail=path.read_text(encoding="utf-8",errors="replace")[-1200:]
                for v in redactions:tail=tail.replace(v,"[redacted]")
                print("SERVICE DIAGNOSTIC",role,tail,flush=True)
        raise
    finally:
        for p in processes.values():
            if p.poll() is None:p.terminate()
        for p in processes.values():
            try:p.wait(timeout=15)
            except subprocess.TimeoutExpired:p.kill();p.wait(timeout=10)
        run([*compose,"down","--volumes","--remove-orphans"],timeout=90)
        if run(["docker","ps","-aq","--filter","label=com.docker.compose.project="+project]):
            raise RuntimeError("Owned container cleanup incomplete")
        if run(["docker","volume","ls","-q","--filter","label=com.docker.compose.project="+project]):
            raise RuntimeError("Owned volume cleanup incomplete")
        cfg.unlink(missing_ok=True)
    if not success:raise RuntimeError("Incomplete fixture capture")
    result={"environment":label,"variant":variant,"services":list(ROLES),"serviceProcesses":4,"cleanup":"PASS",
            "sourceCommit":version,"observations":60,"elapsedSeconds":round(time.monotonic()-started,3),
            "captureManifestSha256":hashlib.sha256((out/label/"manifest.json").read_bytes()).hexdigest()}
    write(out/(label+"-environment.json"),result);return result
def compare(cp,out,name,baseline,candidate,expected):
    text=call(["java","-Xmx256m","-cp",cp,"io.causalqa.subscriptionflow.Journey","compare",out/baseline,out/candidate,out/name],expected=expected)
    result=json.loads(text.splitlines()[-1])
    if not result["complete"] or result["releaseAllowed"]!=(expected==0):raise RuntimeError("Invalid comparison outcome")
    if expected==0:assert result["status"]=="PASS" and not result["signatures"]
    else:assert result["status"]=="REGRESSION" and "invariant|upgrade-billing-net" in result["signatures"] and "invariant|upgrade-event-money" in result["signatures"]
    print(name,result["status"],flush=True);return result
def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument("--jar",type=Path,required=True);parser.add_argument("--out",type=Path,required=True)
    a=parser.parse_args()
    if os.environ.get("GITHUB_ACTIONS")!="true" or os.environ.get("RUNNER_ENVIRONMENT")!="github-hosted":
        raise RuntimeError("Use a fresh hosted CI worker; local Docker environments are not modified")
    jar=a.jar.resolve(strict=True);out=a.out.resolve();out.mkdir(parents=True,exist_ok=False)
    version=call(["git","-C",REPO,"rev-parse","HEAD"])
    if version!=os.environ["GITHUB_SHA"]:raise RuntimeError("Fixture source revision mismatch")
    with tempfile.TemporaryDirectory(prefix="causalqa-subflow-",dir=os.environ["RUNNER_TEMP"]) as temp:
        root=Path(temp);classes=root/"classes";classes.mkdir()
        sources=sorted((Path(__file__).resolve().parent/"src/main/java").rglob("*.java"))
        call(["javac","-J-Xmx256m","--release","21","-encoding","UTF-8","-Xlint:all","-Werror","-cp",jar,"-d",classes,*sources],timeout=45)
        cp=os.pathsep.join((str(classes),str(jar)))
        proofs=[live(root,cp,version,out,label,variant) for label,variant in
                [("baseline","CLEAN"),("same-version","CLEAN"),("proration-control","PRORATION_SHORT")]]
        control=compare(cp,out,"control-result","baseline","same-version",0)
        defect=compare(cp,out,"regression-result","baseline","proration-control",2)
    write(out/"summary.json",{"status":"PASS","sourceCommit":version,"jarSha256":hashlib.sha256(jar.read_bytes()).hexdigest(),
         "scope":"Real four-service SubscriptionFlow demo, independent PostgreSQL databases, Kafka, REST, explicit workflow oracles",
         "environments":proofs,"sameVersion":control,"controlledRegression":defect})
    print("SUBSCRIPTIONFLOW ACCEPTANCE PASS",flush=True)
if __name__=="__main__":main()
