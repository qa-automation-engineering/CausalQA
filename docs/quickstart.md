# CausalQA: first run

[По-русски](quickstart_RU.md) · [Detailed guide](guide.md) · [Connect an application](workflows.md)

## Start the application

Install Java 21 and extract **CausalQA-portable.zip** into a writable folder. Open a terminal in that folder:

```sh
java -jar causalqa.jar serve
```

Open the URL printed in the terminal, normally **http://127.0.0.1:18780**. Keep the terminal running. Stop the application with **Ctrl+C**.

Windows PowerShell also supports `.Start-CausalQA.ps1`. Linux supports `./start.sh`. If port 18780 is occupied, use `java -jar causalqa.jar serve --port 0` and open the assigned address printed in the terminal. Java 21 must be selected by `JAVA_HOME` or `java -version`.

## Detect the included refund defect

1. Open **Comparison**. Leave **Commerce / orders**, seed **42** and **Refund short (defect)** selected.
2. Select **Run comparison**. Wait for **Comparison saved**.
3. **REGRESSION / Release blocked** means the candidate violated a business rule. The example deliberately refunds too little money.
4. Read **Behavior differences** and the **compensated-money** failure under **Business invariants**. **First observed divergence** shows the earliest divergent observations in the declared dependency graph.
5. Select **Open offline report**, or download HTML, JSON, CSV or JUnit XML. The HTML export opens after the application stops.

The decision and counts describe the complete comparison. A visible search filter narrows displayed rows only. Select **Clear search** to restore the findings.

## Compare a clean control

Choose **Clean control**, then **Run comparison**. A complete permitted comparison shows **PASS** or **EXPECTED_CHANGE / Release allowed**. Changing the candidate clears the previous decision.

Changing the seed requires **Load plan**. The Run button stays disabled until the new seed is applied. Loading a generated plan replaces the scenario and policy; save edits first.

## Reproduce and save

Run the refund defect again. Select signature **invariant|compensated-money**, then **Minimize**. Wait for **fresh reproduction verified** and open the reduced-run evidence. The reduced scenario preserves the selected failure and its prerequisites; the search is bounded.

In **Projects**, enter a name and select **Save current plan**. **Open** restores its validated scenario and policy. **Run history → Inspect** opens saved comparison evidence. Projects, jobs and evidence remain in the selected store after restarting; the editor's unsaved changes do not.

## CLI and CI

```sh
java -jar causalqa.jar demo --fixture orders --variant CLEAN --store demo-results
java -jar causalqa.jar demo --fixture orders --variant REFUND_SHORT --store demo-results
```

The JSON result includes an absolute `reportPath`; open that file. Exit codes: **0** allowed/success; **2** confirmed regression; **3** blocked, incomplete or invalid; **4** infrastructure/evidence error. A regression example exits 2 because the release gate detected its deliberate defect.

## Your own application

Use **Environments → User workflow** to configure both local test environments, then edit and validate the scenario and policy. Confirm ownership before execution: workflows may modify synthetic test data. Follow [workflows.md](workflows.md) for supported operations, resets, observations and limits. Built-in examples run without Docker; PostgreSQL/Kafka integration labs have separate prerequisites.
