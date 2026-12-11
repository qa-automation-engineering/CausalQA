# CausalQA

Distributed regression intelligence for Java 21. Run the same business workflow against isolated baseline and candidate environments, compare exact structured observations, check business invariants and reproduce a smaller failing scenario.

[Русский](README_RU.md) · [Guide](docs/guide.md) · [Acceptance](docs/acceptance.md) · [Verification runs](https://github.com/qa-automation-engineering/CausalQA/actions) · [Website](https://qa-automation-engineering.github.io/CausalQA/)

## Start

Download the portable distribution from [Releases](https://github.com/qa-automation-engineering/CausalQA/releases). Install Java 21, extract the package and run `Start-CausalQA.ps1` on Windows or `./start.sh` on Linux. Open http://127.0.0.1:18780.

```sh
java -jar causalqa.jar serve
java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT
```

The second command deliberately detects a synthetic refund regression and exits with code 2. A clean comparison exits 0. Reports remain usable after the tested services stop.

## Capabilities

- Typed dependency workflows with captures, preconditions, branches, bounded polling and reverse-order compensation.
- HTTP requests, descriptor-driven unary gRPC, approved read-only PostgreSQL projections, bounded Kafka snapshots and explicit Jaeger trace observations.
- Exact decimal and 64-bit values, identity mapping, keyed/unordered collections, scoped tolerances and explicitly permitted changes.
- Independent invariants, evidence-based divergent frontiers and dependency-preserving minimization with fresh reproduction.
- Separate stability classification, fail-closed release gates and HTML, JSON, CSV and JUnit XML exports.
- Spring Boot backend; React and TypeScript workspace with thirteen sections, persistent projects, background jobs, cancellation and SQLite results catalog.
- Commerce and distributed subscription demonstrations; native OrderFlow cancellation acceptance.

Imported captures never select network destinations. Native execution accepts explicitly configured local test-lab connections. Unary gRPC is supported; streaming RPC is rejected before execution. OpenAPI 3.1 response import uses a documented bounded JSON Schema subset and rejects unsupported rules.

## Verify and build

```sh
cd web-ui
npm ci
npm run build
cd ..
./mvnw -B -Pcoverage,quality -Dcausalqa.test.profile=full clean verify
python3 scripts/verify-maven-package.py --out verification-runs/maven
python3 scripts/package-release.py --out verification-runs/package
```

Windows uses `mvnw.cmd`. The Maven package includes native drivers and the web application. `scripts/build.py` produces a smaller offline core/fixture build; it does not include Spring, SQLite or native protocol drivers.

Required release evidence includes three clean regressions, aggregate algorithmic coverage (85% lines / 75% branches), native database/broker checks, a real browser, independent service journeys and clean Windows/Linux package installations. Results are source-bound; inspect each run rather than treating historical checkpoints as evidence for another revision.

## License

MIT for CausalQA source. Bundled dependencies retain their own licenses. No production capacity, universal root-cause accuracy or measured engineer-time savings are claimed.
