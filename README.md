# CausalQA

**Compare backend versions, detect business regressions and reproduce failures.**

CausalQA runs the same workflow against a reference backend version (baseline) and a changed version (candidate). It compares API responses, database state and events, checks business rules, and saves a reduced scenario that reproduces a detected regression.

[![Verification](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/validation.yml/badge.svg)](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/validation.yml)
[![Portable distribution](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/package-verification.yml/badge.svg)](https://github.com/qa-automation-engineering/CausalQA/actions/workflows/package-verification.yml)

[Download 1.0.1](https://github.com/qa-automation-engineering/CausalQA/releases/tag/v1.0.1) В· [Р СѓСЃСЃРєРёР№](README_RU.md) В· [First run](docs/quickstart.md) В· [User guide](docs/guide.md) В· [Connect a workflow](docs/workflows.md) В· [Verification](docs/verification-1.0.1.md) В· [Website](https://qa-automation-engineering.github.io/CausalQA/)

![CausalQA workspace showing a detected refund regression, exact financial differences and a blocked release decision](docs/images/workspace.png)

*Actual workspace from a hosted Chromium acceptance run. [Run and screenshot details](docs/images/browser-summary.json).*

## The problem it solves

An HTTP request can succeed while a refund is short, an event is missing or a subscription keeps the wrong entitlement. A useful regression decision must connect these observations to business rules and retain enough evidence to reproduce the failure.

CausalQA executes a declared workflow in two isolated environments, compares typed observations and checks independent invariants. A confirmed refund regression produces `REGRESSION`, blocks release and identifies the failing `compensated-money` invariant. Missing mandatory evidence also blocks release.

## Try it

Install **Java 21**, extract **CausalQA-portable.zip** from the release, then start the workspace:

```sh
java -jar causalqa.jar serve
```

Open **http://127.0.0.1:18780**. Select **Run comparison** to detect the included deliberate refund error; choose **Clean control** for a permitted comparison. [Step-by-step walkthrough](docs/quickstart.md). Windows users can run `Start-CausalQA.ps1`; Linux users can run `./start.sh`.

For a complete CLI experiment:

```sh
# Clean control: exit 0
java -jar causalqa.jar demo --fixture orders --variant CLEAN --store demo-results

# Deliberate refund defect: exit 2
java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT --store demo-results
```

The second command succeeds as a defect-detection experiment. Its nonzero exit code can block a CI release. Open the absolute `reportPath` printed in the JSON result; reports remain usable after the tested services stop. The standalone release JAR is named `causalqa-1.0.1.jar`.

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

Release **1.0.1** includes first-run guidance, configuration/result isolation, corrected display preferences and real download acceptance. Its [source-bound verification](docs/verification-1.0.1.md) is attached to the release. Publication requires all seven hosted acceptance workflows to pass for the exact merged source tree.

The following measurements belong to **1.0.0**, which passed the seven gates:

| Check | Recorded result |
| --- | --- |
| Full Maven suite | **641 tests**, zero failures, errors or skips |
| Independent full regressions | **597 checks Г— 3 fresh runs**, all passed |
| Algorithmic core coverage | **96.49% lines / 78.84% branches**, eight declared modules |
| Installation | Windows, two Linux jobs and a real Linux container |
| Integration and UI | PostgreSQL, Kafka, unary gRPC, real Chromium, OrderFlow and SubscriptionFlow journeys |

The suites have different scopes; repeated executions are not additional unique tests. The [verification report](docs/verification-1.0.0.md) includes run links, source revisions and whole-application coverage.

[Release verification and run links](docs/verification-1.0.0.md) В· [Executable acceptance criteria](docs/acceptance.md) В· [Latest Actions runs](https://github.com/qa-automation-engineering/CausalQA/actions)

The release includes **CausalQA-verification.zip** and **SHA256SUMS**. Historical development measurements remain under `docs/evidence/`.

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

Use `mvnw.cmd` and `python` on Windows. The Maven package includes native drivers and the web application. `scripts/build.py` produces a smaller offline core/fixture build.

## Scope

Native destinations are explicit local test-lab connections. Unary gRPC is supported; streaming RPC is rejected. OpenAPI 3.1 response import supports a documented bounded schema subset and rejects unsupported rules. The dependency frontier reports observed divergence; it does not prove a physical root cause.

[MIT license](LICENSE) В· [Contributing](CONTRIBUTING.md) В· [Security](SECURITY.md)
