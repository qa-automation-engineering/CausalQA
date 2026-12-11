# Acceptance and evidence

A release is accepted only from a clean, identified Git revision. A green documentation page or a historical checkpoint is not a substitute for the following executable gates.

| Gate | Implementation and evidence |
| --- | --- |
| Full unique catalogue, no failures or skips | Maven full profile; normalized JUnit and `verify-maven-package.py` |
| Core coverage: lines >=85%, branches >=75% | Aggregate JaCoCo across the eight declared algorithmic modules |
| Source / bytecode correctness | `-Pquality`: Checkstyle and high-priority SpotBugs findings fail the build |
| Three complete clean regressions | `scripts/regression.py`; separate fresh output directories |
| SQL and Kafka real transports | NativeWorkflowIT, disposable PostgreSQL/Kafka, three independently provisioned repetitions |
| Native gRPC | Real Netty test servers, descriptor constraints, exact 64-bit values, deadline failure |
| Real UI | Playwright: comparisons, minimization, exports, thirteen sections, user HTTP workflows, decimal round-trip, persistence and narrow viewport |
| Independent domains | Live OrderFlow cancellation and four-service SubscriptionFlow acceptance |
| Installation | Two Linux runs, Windows clean extraction, full shaded JAR, launchers, exports and container execution |
| Performance | Recorded 1k/10k/100k observations with explicit JVM/configuration and source provenance |

Hosted jobs upload machine-readable results and reports. JUnit properties containing workstation paths are removed from published summaries. File hashes detect accidental changes; they do not prove authorship or establish a cryptographic trust service.

## Product limits

Native destinations are explicit loopback test-lab connections. SQL uses named approved SELECT projections, prepared parameters and a read-only transaction. Kafka is an explicitly selected bounded snapshot and does not commit offsets. Protobuf supports unary requests; streaming methods fail validation. Trace service-edge projection is explicitly selected and does not claim complete span-graph equivalence.

Workflow limits: 500 steps, 1 MiB per HTTP response, 4 MiB retained observations, bounded deadlines/polls, explicit compensation. Cross-environment endpoints/resources must be isolated. Minimization requires explicit reset operations on both environments and independently verifies its reduced replay.

OpenAPI response import supports 3.1 JSON/YAML, explicit operationId/status/application-json schema and reachable local components. Remote references, recursion and unsupported validation keywords are rejected. The schema validator supports types, properties, required/additional properties, arrays, local definitions, enum/const, numeric/string/array bounds and logical composition. It does not silently approximate a full OpenAPI implementation.

No numerical claim of developer productivity, complete causal attribution, production throughput or universal defect detection is made.
