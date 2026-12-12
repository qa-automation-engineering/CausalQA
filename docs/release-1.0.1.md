# CausalQA 1.0.1

This release completes the first-run workflow and fixes issues reproduced in the packaged browser application.

- The workspace explains the deliberate refund defect and displays whether a release is allowed or blocked.
- A changed candidate, plan, seed, scenario, policy or connection clears the previous decision. A changed seed must be applied before execution.
- Row limits accept normal typing and persist correctly. Active search filters are visible and can be cleared; a filtered empty table cannot appear to be a clean comparison.
- Local English/Russian first-run help covers clean and failing comparisons, evidence, minimization, projects and restart behavior.
- Portable instructions describe the extracted application. UTF-8 CLI JSON includes the absolute report path while preserving existing fields; clean installation exercises paths with spaces and Unicode.
- Browser acceptance exercises real report downloads, settings and configuration changes on Windows and Linux.

## Install

Install Java 21, extract **CausalQA-portable.zip**, then run:

```sh
java -jar causalqa.jar serve
```

Open the printed local URL. Select **Run comparison** to detect the included defect; choose **Clean control** for a permitted comparison. [First-run instructions](https://github.com/qa-automation-engineering/CausalQA/blob/main/docs/quickstart.md) · [На русском](https://github.com/qa-automation-engineering/CausalQA/blob/main/docs/quickstart_RU.md).

The standalone JAR is **causalqa-1.0.1.jar**; use that filename in the command if downloading it separately.

## Release evidence

**CausalQA-verification.zip** contains the accepted source tree, seven hosted gate links, unique Maven test results, coverage and clean-install verification. **SHA256SUMS** covers the published assets. The portable manifest binds every packaged file to its SHA-256 and source revision.

The following results are generated from this publication's verified files.
