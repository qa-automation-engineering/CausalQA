# Acceptance against original specification 1.0

The build is a usable development implementation of the comparison engine, not a v1.0.0 release. Measured evidence is provided for the implemented scope only.

| Requirement | Status / boundary |
|---|---|
| Java 21; 12–16 source modules | 16 compiled source modules; offline JDK and dependency-resolved Maven builds |
| Scenario compiler, replay, comparison, invariants, causal analysis, minimizer, classifier, gate | Implemented and exercised in bundled scope; general branching/YAML and external execution absent |
| Two test domains | Real synthetic local HTTP fixtures, orders and subscriptions; not the existing full OrderFlow or independent deployed SubscriptionFlow |
| REST/gRPC/PostgreSQL/Kafka/OpenTelemetry | Real fixed local HTTP calls; native read-only PostgreSQL, Kafka and gRPC verified together (18 + 16 checks); traces offline; complete application replay still absent |
| 30 business defects | Controlled local business variants, each with a designated oracle |
| 30 acceptable controls | 12 live fixture comparisons and 18 offline comparison controls |
| ≥400 checks | Executed catalog and detailed results; original per-category minima not all satisfied (notably live native adapters, UI and minimizer) |
| Three complete repetitions | Full implemented-scope regression in fresh runner JVMs; see actual evidence |
| Benchmarks | Actual synthetic algorithm measurements at 1k/10k/100k; no pre-approved production budgets or engineer-time experiment |
| Coverage ≥85% lines / ≥75% branches | Aggregate algorithmic core: 96.69% lines / 83.85% branches; combined thresholds pass. Whole application: 63.43% lines / 61.02% branches. Separate JVMs and native runs are outside this instrumentation; see coverage summary. |
| Web / CLI | Functional local browser workspace and CLI; original Spring Boot/React stack and all 13 planned sections not complete |
| Maven, wrapper, Docker, Jenkins, CI | Official Maven Wrapper, real Maven build and hosted validation passed; five workflows and Jenkinsfile provided; Docker and Jenkins acceptance not executed |
| Portable package | Java JAR, launchers, examples and reports; requires installed Java 21 |
| Public repository, GitHub Pages, release 1.0.0 | Source is in a private repository; no public 1.0.0 release; final specification is not closed |

Do not infer production safety, universal accuracy, exact engineer-time savings, or independently reviewed release status from the synthetic experiments.
