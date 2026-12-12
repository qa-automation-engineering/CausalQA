# CausalQA engineering and user guide

[User-defined HTTP/gRPC/SQL/Kafka workflows, contracts and minimization](workflows.md)

## 1. Purpose

Compare business behavior rather than raw response strings. The decision is derived from typed observations, an explicit comparison policy and business invariants. Unknown or incomplete mandatory evidence blocks release.

## 2. Installation

Use a JDK/JRE 21 installation. Extract the portable archive. On Windows run `causalqa.cmd --help` or `Start-CausalQA.ps1`; on Linux use `./causalqa.sh --help` or `./start.sh`. The launchers locate the bundled JAR or a locally built JAR. No external service or paid license is required for the implemented scope. A clean extraction has no pre-existing run history.

## 3. First demonstration

Run `java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT --store demo-results`. Inspect its JSON result and open the absolute `reportPath`. The [first-run guide](quickstart.md) explains the complete browser workflow. The controlled candidate returns an incorrect refunded amount. The engine reports an explicit financial invariant failure and returns 2, which represents a successful defect-detection experiment, not a crash.

## 4. Architecture

```mermaid
flowchart LR
  S[Scenario compiler] --> E[Owned environment manager]
  E --> B[Baseline fixture JVM]
  E --> C[Candidate fixture JVM]
  B --> O[Typed observations]
  C --> O
  O --> D[Semantic comparison]
  O --> I[Invariants]
  O --> G[Explicit dependency DAG]
  D --> Q[Classification and release gate]
  I --> Q
  G --> Q
  Q --> V[Verified evidence store]
  Q --> M[Bounded minimizer and fresh replay]
  V --> UI[CLI and local browser workspace]
```

Sixteen source modules: core (JSON/model), scenario (compiler), diff, invariants, causality, fixtures, environment, replay, classification, plans, minimizer, observation, evidence, application, server and CLI. The Maven reactor builds all modules and packages the native runtime. The optional offline compiler builds the dependency-free core and bundled fixtures.

## 5. Environment management

The environment manager starts each fixture in a new child JVM with bounded memory. Ports are assigned dynamically on loopback. Service readiness waits at most 30 seconds per owned JVM and shares a 60-second startup budget across the environment; exhausted startup kills only its owned children and blocks the run. A private per-run session distinguishes the owned process. Sequential mode reduces concurrent resource use; parallel mode starts independent baseline and candidate JVMs. The replay engine permits parallel independent reads, not ambiguous shared-object writes. The manager terminates its own children on close. It does not operate a user's Docker or database installation.

## 6. Scenario DSL

Generate a valid plan with `java -jar causalqa.jar init --fixture orders --out my-plan`. JSON schema version 1 includes a name, fixture, seed and finite steps. Every step has an ID, operation, dependency list, arguments and a `required` flag. References are objects of the form `{"ref":"create.id"}`. The compiler validates known operations, scalar types, references, causal dependencies and read/write order. Cycles, missing inputs and conflicting writes are rejected. Live operations: CREATE, ADJUST, CONFIRM, RENEW, CANCEL, VIEW, SNAPSHOT, EVENTS and CATALOG. RENEW belongs to the subscription domain. OBSERVE is reserved for normalized recorded input. CLI scenario and policy inputs accept JSON or a bounded YAML subset with two-space indentation, JSON-compatible scalar values, and JSON flow values. Tags, aliases, anchors, directives, merges and block scalars are rejected. Schema version 2 user workflows additionally support explicit branches, bounded polling and reverse-order compensation; see workflows.md. Arbitrary URLs and scripts are intentionally outside the executable capabilities.

## 7. CLI

`init` creates a scenario and policy; `validate` checks them; `demo` runs a supplied fixture plan; `run` executes a user-edited supported fixture plan; `compare` compares stored observations; `minimize` searches for a smaller reproducing plan; `report` exports html/json/csv/junit; `gate` verifies a saved bundle and returns the computed decision; `history` lists bundles; `serve` starts the browser workspace. Use `--help` for arguments. Exit 0: allowed/success; 2: confirmed regression; 3: incomplete/blocked/invalid; 4: infrastructure/evidence error. Store path defaults to `causalqa-runs`.

## 8. HTTP and observation boundaries

The fixed HTTP adapter uses only capabilities of bundled services. The commerce fixture bundles cooperating loopback services; SubscriptionFlow uses four independent service JVMs with isolated state. The observation model records HTTP, projections and an event journal. The recorded importer accepts typed SQL, Kafka, gRPC, HTTP, trace, metric, event and projection observations without contacting any external source. It checks matching scenario digest, seed, observation identities, provenance and completeness. The caller supplies and is responsible for authenticating/sanitizing external data. Native Maven packaging includes read-only PostgreSQL, Kafka and gRPC adapters. The fixed OrderFlow cancellation journey collects live REST, database, broker, stock and Jaeger-exported OpenTelemetry observations. SubscriptionFlow additionally has a four-service PostgreSQL/Kafka-backed demonstration, exercised by its hosted acceptance workflow. These are bounded adapters for the declared owned labs, not arbitrary external targets.

## 9. Semantic comparison

Comparison preserves missing versus null, type, exact numbers and object fields. Rules are attached to a specific observation identity and JSON pointer. Available modes: UUID (consistent bijective identity mapping), TIME (explicit tolerance), TOLERANCE, UNORDERED (multiset), KEYED (unique logical identity), ALLOW_ADDED and ALLOW_VALUE. No automatic wildcard suppression of business fields. Unordered arrays retain multiplicity; duplicate logical keys or invalid normalization cannot silently pass. See the generated `examples/` policies.

## 10. Business invariants

An invariant has a stable ID, an expression and optional explicit dependencies. The expression tree uses literal values, observation/JSON-pointer references, and a bounded set of arithmetic, relational, boolean, collection and ordering operations. Exact decimal arithmetic prevents binary floating-point rounding in financial decisions. Missing required inputs produce UNKNOWN rather than PASS. The baseline must satisfy the oracle; a defective baseline cannot establish a trusted release decision.

## 11. Causal analysis

Edges are explicit observation parents. For bundled fixtures these are derived from the compiled step dependencies and the observed projections belonging to the parent response. Recorded captures must declare their expected parents. The engine validates the DAG and computes the first divergent frontier: divergent nodes with no divergent ancestor. It does not infer a root cause from wall-clock proximity, invent trace relationships or establish physical causation. The browser shows a node/parent view; the report preserves the graph data.

## 12. Scenario minimization

Choose an observed regression signature. Required steps, its observation dependencies, invariant dependencies and transitive prerequisites are protected. The reducer tests dependency-closed removals, retains only matching observed regressions, and respects trial/time budgets. A final fresh replay is saved separately. A stopped search is not proof of minimality. Minimization supports reproducible bundled live fixtures and user workflows with explicit resets on both environments; imported recordings cannot establish a fresh replay.

## 13. Classification and release gate

PASS and EXPECTED_CHANGE are allowed only with complete valid evidence. REGRESSION blocks the release; FLAKY, INCONCLUSIVE, BLOCKED and INFRA_ERROR do not permit it. The comparison engine offers a stability classifier for independent repeated comparisons, distinguishing missing evidence, mixed outcomes and differing signatures. Use stability --ids bundle1,bundle2 --store my-runs to aggregate independent verified bundles of identical scenario, policy and version pair. Mixed, missing, incomplete or reused evidence does not permit release.

## 14. Web workspace

`java -jar causalqa.jar serve --port 18780 --store my-runs` starts a loopback Java HTTP server. The browser UI provides comparison, scenario/policy editing, validated persistent projects, causal dependency view, history and HTML/JSON/CSV/JUnit exports. Saved projects preserve scenario and policy digests and can be reopened after restarting the application. Execute a controlled example, view structured differences, select a signature for reduction, and open the saved offline report. The native package uses Spring Boot and a React/TypeScript frontend with thirteen sections. Background jobs persist across reloads, support cancellation and recover interrupted state after restart. A SQLite catalog indexes verified evidence. One live comparison is accepted at a time. The smaller offline build uses a JDK runtime fallback.

## 15. Evidence, CI and reproducibility

A bundle contains scenario, policy, baseline, candidate, computed comparison, HTML report, CSV findings, JUnit XML and a SHA-256 manifest. The loader verifies all expected files and recalculates the result; it refuses inconsistent evidence. Hashes detect inconsistent files, not malicious authorship. `scripts/build.py` produces a source fingerprint for all source modules and build-critical scripts. `scripts/regression.py` performs three independent full verification JVM runs and retains actual results. GitHub Actions execute Maven, native demonstration, portable installation, browser and container verification. The Jenkinsfile is an integration example; hosted Jenkins execution is not established. Publication is separate from the distribution gate.

## 16. Test strategy and measurements

The catalog contains algorithm unit cases, compiler negative cases, independent reference comparisons, evidence checks, real local HTTP experiments, allowed-change controls and browser API verification. Controlled defects have designated business signatures; infrastructure failures are not counted as detection. The permitted-change set includes live fixture pairs and distinct offline data comparisons. Benchmarks use 1,000, 10,000 and 100,000 observations, two warmups and five measured samples per workload. Report p50/p95 and heap snapshots, not production throughput or peak RSS. See [1.0.0 verification](verification-1.0.0.md) and its source-bound hosted artifacts. Files under `evidence/` retain historical development measurements for their identified revisions.

## 17. Troubleshooting and limits

Select Java 21 if the build reports a version mismatch. Close an earlier local server or choose a free port if startup fails. Open the literal loopback URL printed by the server, not a public host. Run comparisons against a new evidence store if a bundle has been edited. An incomplete run blocks release. The tool supports the documented local fixtures and native observation workflows; see `acceptance.md` for the executable acceptance gates and explicit product limits.
