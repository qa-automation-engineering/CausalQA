# CausalQA 1.0.0 — verified release

Accepted source: `12b66632da041905de4c8b28f3d814060bdad897` ([PR #4](https://github.com/qa-automation-engineering/CausalQA/pull/4)). Publication source: `12d10bab20a72ed58a31c5393ca6290a3f688308`. The publication gate checks that their Git trees match and all seven acceptance workflows passed.

## Hosted acceptance

| Workflow | Result | Executed evidence |
| --- | --- | --- |
| Three complete clean regressions | PASS | [Run 48830275726](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275726) |
| SubscriptionFlow distributed acceptance | PASS | [Run 48830275683](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275683) |
| Pull request validation | PASS | [Run 48830275587](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275587) |
| Live OrderFlow acceptance | PASS | [Run 48830275569](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275569) |
| Native user-workflow acceptance | PASS | [Run 48830275560](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275560) |
| Browser workspace acceptance | PASS | [Run 48830275554](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275554) |
| Verified portable distribution | PASS | [Run 48830275531](https://github.com/qa-automation-engineering/CausalQA/actions/runs/48830275531) |

## Executed results

| Measurement | Result and scope |
| --- | --- |
| Full Maven verification | 641 unique test identities; 0 failures, 0 errors, 0 skips |
| Independent clean regressions | 597 checks × 3 fresh runner JVMs; 1,791 successful executions; no failures or skips |
| Algorithmic coverage | 96.49% lines / 78.84% branches across eight declared core modules |
| Whole-application coverage | 69.06% lines / 56.16% branches in the aggregate Maven JVM |
| Real browser | 21 checks, including all thirteen sections, financial regression, fresh minimization, exports, exact decimals, cancellation, persistence and mobile layout |
| Clean installation | Windows and two independent Linux jobs, plus a real Linux container |
| Native workflows | Disposable PostgreSQL/Kafka and real unary gRPC servers |
| Independent domains | Live OrderFlow cancellation and a four-service SubscriptionFlow lifecycle |

The core modules are core, scenario, diff, invariants, causality, classification, replay and minimizer. Coverage excludes child fixture JVMs and separate native acceptance runs. The 597-check repeated catalogue and 21 browser checks are different suites; their counts must not be added to 641 as unique tests.

The accepted pull-request test checkout was `ed1524e8281b1e75b751c62e122a56175e828523`. Its source fingerprint was `132dca0666355656e86dbc0f0b6bb57de64e7ed833be0ce79d804b78d071295e`. Pull-request merge commits and publication commits have different Git identities; publication verifies identical accepted source trees.

## Download and verify

The [1.0.0 release](https://github.com/qa-automation-engineering/CausalQA/releases/tag/v1.0.0) contains the portable distribution, standalone JAR, a verification archive and SHA256SUMS. The publication workflow rebuilds the accepted source, reruns the full Maven verification and verifies the packaged application before uploading assets.

- **CausalQA-verification.zip**: source-bound readiness, normalized JUnit, JaCoCo and package verification.
- **SHA256SUMS**: digests of the downloadable release assets.
- **Actions artifacts**: complete run-specific installation, browser, native workflow, domain and regression evidence at the links above.
- **[Browser provenance](images/browser-summary.json)**: exact screenshot hashes and its hosted run.

Hashes detect accidental changes; they are not an authorship or cryptographic trust service.

## Historical evidence

Files under `docs/evidence/` preserve earlier development checkpoints, including 0.1.0. Their limitations and measurements belong to those revisions. Use the release tag and source-bound artifacts above to assess 1.0.0.

No production-throughput, universal root-cause accuracy or measured engineer-time savings are claimed.
