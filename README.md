# CausalQA

**Distributed regression intelligence for Java backends.**

Run the same business journey against baseline and candidate environments. Compare responses, database state, events and service dependencies. Keep a reproducible explanation of every release decision.

[![Verification](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/validation.yml/badge.svg)](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/validation.yml)
[![Portable distribution](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/package-verification.yml/badge.svg)](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/package-verification.yml)

[Download 1.0.0](https://github.com/qa-automation-engineering/CausalQA/releases/tag/v1.0.0) · [Русский](README_RU.md) · [User guide](docs/guide.md) · [Connect a workflow](docs/workflows.md) · [Verification](docs/verification-1.0.0.md) · [Website](https://qa-automation-engineering.github.io/CausalQA/)

![CausalQA workspace showing a detected refund regression, exact financial differences and a blocked release decision](docs/images/workspace.png)

*Actual Chromium acceptance run. Baseline is lilac; candidate is mint. [Screenshot provenance](docs/images/browser-summary.json).*

## The problem it solves

An HTTP request can succeed while a refund is short, an event is missing or a subscription keeps the wrong entitlement. A useful regression decision must connect these observations to business rules and retain enough evidence to reproduce the failure.

CausalQA executes a declared workflow in two isolated environments, compares typed observations and checks independent invariants. A confirmed refund regression produces `REGRESSION`, blocks release and identifies the failing `compensated-money` invariant. Missing mandatory evidence also blocks release.

## Try it

Install **Java 21**, extract **CausalQA-portable.zip** from the release, then start the workspace:

```sh
java -jar causalqa.jar serve
```

Open **http://127.0.0.1:18780**. Windows users can run `Start-CausalQA.ps1`; Linux users can run `./start.sh`.

For a complete CLI experiment:

```sh
# Clean control: exit 0
java -jar causalqa.jar demo --fixture orders --variant CLEAN --store demo-results

# Deliberate refund defect: exit 2
java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT --store demo-results
```

The second command succeeds as a defect-detection experiment. Its nonzero exit code can block a CI release. Open the saved `report.html` in the printed evidence bundle; reports remain usable after the tested services stop. The standalone release JAR is named `causalqa-1.0.0.jar`.

## Engineering capabilities

| Area | Implemented behavior |
| --- | --- |
| Workflow execution | Typed dependencies and captures, preconditions, explicit branches, bounded polling, cancellation and reverse-order compensation |
| Native observations | HTTP, descriptor-driven unary protobuf gRPC, approved read-only PostgreSQL projections, bounded Kafka snapshots and explicit Jaeger trace observations |
| Semantic comparison | Exact decimals and 64-bit values, identity mapping, keyed/unordered collections, scoped tolerances and explicitly permitted changes |
| Business decisions | Independent invariants, divergent dependency frontiers, stability classification and a release gate that blocks incomplete evidence |
| Reproduction | Dependency-preserving scenario reduction followed by a separate fresh replay |
| Workspace | Spring Boot, React/TypeScript, thirteen sections, durable projects, background jobs and a SQLite results catalog |
| Evidence | Verified bundles and offline HTML, JSON, CSV and JUnit XML exports |

### Execution and evidence

```mermaid
flowchart TD
  W["Compiled workflow and policy"] --> B["Isolated baseline"]
  W --> C["Isolated candidate"]
  B --> O["Typed observations"]
  C --> O
  O --> D["Semantic comparison"]
  O --> I["Business invariants"]
  O --> G["Dependency frontier"]
  D --> V["Decision and verified evidence"]
  I --> V
  G --> V
  V --> M["Reduced scenario and fresh replay"]
```

Sixteen Java modules separate the model, scenario compiler, execution, comparison, invariants, causality, classification, minimization, evidence, application, server and CLI. Java 21 implements the engine and primary tests; Python coordinates experiments and evidence checks; TypeScript implements the browser workspace.

## Verification you can inspect

The 1.0.0 publication requires **seven hosted acceptance workflows**, all passing for the exact accepted source tree. They cover full verification, three clean regressions, native SQL/Kafka/gRPC, a real browser, independent OrderFlow and SubscriptionFlow journeys, Windows/Linux installation and a real container.

[Release verification and run links](docs/verification-1.0.0.md) · [Executable acceptance criteria](docs/acceptance.md) · [Latest Actions runs](https://github.com/qa-automation-engineering/CausalQA/actions)

The release includes **CausalQA-verification.zip** and **SHA256SUMS**. Measured coverage applies to the eight declared algorithmic modules; repeated executions are not additional unique tests. Older files under `docs/evidence/` describe their own development revisions.

## Build from source

```sh
cd web-ui
npm ci
npm run build
cd ..
./mvnw -B -Pcoverage,quality -Dcausalqa.test.profile=full clean verify
python3 scripts/verify-maven-package.py --out verification-runs/maven
python3 scripts/package-release.py --out verification-runs/package
```

Use `mvnw.cmd` on Windows. The Maven package includes native drivers and the web application. `scripts/build.py` produces a smaller offline core/fixture build.

## Scope

Native destinations are explicit local test-lab connections. Unary gRPC is supported; streaming RPC is rejected. OpenAPI 3.1 response import supports a documented bounded schema subset and rejects unsupported rules. The dependency frontier reports observed divergence; it does not prove a physical root cause.

[MIT license](LICENSE) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)
