# CausalQA — Distributed Regression Intelligence Engine

Java 21 regression analysis for business workflows: execute identical scenarios, compare structured observations, evaluate explicit invariants, inspect causal dependencies and reproduce a smaller failing scenario.

[Русский](README_RU.md) · [User and engineering guide](docs/guide.md) · [Scope and acceptance](docs/acceptance.md) · [Executed verification](docs/evidence/summary.json)

**Development build 0.1.0.** The comparison engine executes two isolated synthetic HTTP systems. Native read-only PostgreSQL, Kafka and gRPC adapters collect fixed business observations from an explicitly authorized local OrderFlow lab. Trace imports are offline. Full OrderFlow replay, independent distributed SubscriptionFlow and the final acceptance gate remain open.

**Executed verification:** 489/489 unit checks in the dependency-resolved Maven baseline, 18/18 PostgreSQL checks and 16/16 combined Kafka/gRPC/SQL checks, including a clean control and an incomplete-refund regression. [Native evidence](docs/evidence/native-transports/summary.json) ? [Verified revision](docs/evidence/native-transports/provenance.json) ? [Hosted CI](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48783631928). Earlier fixture regression evidence is retained separately in [the checkpoint report](docs/evidence/index.html).

## Run

Requires Java 21. The portable distribution contains `causalqa.jar` and launchers; it does not require Maven, Docker, an LLM or network access.

```sh
java -jar causalqa.jar serve
```

Open `http://127.0.0.1:18780`. Select a fixture and candidate, then run a comparison. The browser workspace provides a scenario/policy editor, structured differences, invariant results, an observed dependency graph and run history.

```sh
java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT
java -jar causalqa.jar demo --fixture subscriptions --variant CLEAN
```

The first command deliberately exercises a synthetic refund regression and is expected to return exit code 2. A clean comparison returns 0. Every comparison produces a self-contained evidence directory with HTML, JSON, CSV and JUnit XML reports.

## Engineering design

- Typed dependency-graph compilation; exact decimal arithmetic and explicit identity mapping.
- Fresh child JVMs, independent local HTTP state, bounded execution, deterministic scenario plans.
- Scoped normalization: numeric tolerances, timestamps, UUID identities, keyed and unordered collections, approved changes.
- Independent invariant rules and explicit causal edges. A first divergent observation is not automatically a proven root cause.
- Dependency-closed minimization, real replay, separate fresh reproduction, and fail-closed classification.
- Source-bound test evidence, file hashes and re-computation of stored decisions.

The two synthetic domains cover commerce orders and subscription billing. Each fixture JVM hosts a gateway and three cooperating loopback HTTP services with independent in-memory stores. These are not external production deployments or the complete OrderFlow application.

## Build and verification

Source distribution: JDK 21 and Python 3 are sufficient for the offline core and fixture verification. Native adapters require the Maven package.

```sh
python3 scripts/build.py
python3 scripts/verify.py --profile full --out verification-runs/local-1
python3 scripts/regression.py --out verification-runs/regression-1
python3 scripts/benchmark.py --no-build --out verification-runs/benchmark-1.json
```

The build compiles 16 source modules independently with `-Xlint:all -Werror` and produces `build/causalqa.jar`. The dependency-resolved Maven reactor and first hosted validation have passed. Native connectors require the Maven package: `./mvnw -B package -DskipTests`. Aggregate coverage and Jenkins acceptance remain separate criteria.

Use a new evidence directory for each run. See `docs/evidence/` for the actual verification results and exact source fingerprint.

## License and scope

MIT. Live replay executes only bundled synthetic fixtures. Native OrderFlow observation uses fixed local read-only collectors. The offline importer never connects to an imported destination. No production capacity, universal defect-detection rate, or engineer-time savings are claimed.
