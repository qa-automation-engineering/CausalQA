# CausalQA 1.0.1 verification

[Release, measured results and seven acceptance-run links](https://github.com/qa-automation-engineering/CausalQA/releases/tag/v1.0.1)

The publication workflow accepts a merged pull request only when its exact source tree matches the tested head and all seven required pull-request workflows succeed:

1. Pull request validation
2. Verified portable distribution
3. Native user-workflow acceptance
4. Browser workspace acceptance
5. Three complete clean regressions
6. Live OrderFlow acceptance
7. SubscriptionFlow distributed acceptance

Browser acceptance runs on Linux Chromium and Windows Chrome. In addition to comparison, minimization, durable projects, exact-money HTTP workflows, cancellation and all thirteen sections, it checks first-run help, ordinary row-limit typing, persistence, search visibility, seed application, stale-result clearing, real downloads and narrow-screen layout. Its artifacts retain screenshots and a summary bound to the tested JAR SHA-256.

Download **CausalQA-verification.zip** from the release:

| File | Evidence |
| --- | --- |
| readiness.json | Publication commit, accepted PR head, exact source tree and seven hosted run URLs |
| maven/summary.json | Unique test counts, declared coverage scopes and exact JAR hash |
| maven/junit.xml | Executed cases with workstation paths and environment properties removed |
| maven/jacoco.xml | Aggregate source coverage |
| package/package-verification.json | Source, archive and JAR hashes; clean extraction, launchers, runnable examples, report paths, exports and local help |

Release notes are generated from these verified files and contain the actual test counts and coverage. Historical 1.0.0 measurements in the main README remain explicitly labelled as 1.0.0.

**SHA256SUMS** covers all public release assets. The portable **distribution.json** binds every included file to the publication revision. Built-in browser examples use owned synthetic environments; native and external-application acceptance have their separately named scopes.
