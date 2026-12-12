# CausalQA 1.0.1

Compare backend versions, detect business regressions and keep reproducible evidence.

This portable package contains the ready-to-run application, launchers, examples and guides. Install **Java 21**, open a terminal in this extracted folder and run:

```sh
java -jar causalqa.jar serve
```

Open the printed local URL. Select **Run comparison** to detect the included deliberate refund defect; choose **Clean control** to compare a permitted version. Stop with **Ctrl+C**.

**[First run, step by step](docs/quickstart.md)** · **[По-русски](README_RU.md)** · [Detailed guide](docs/guide.md) · [User workflows](docs/workflows.md)

Windows: `.\Start-CausalQA.ps1`. Linux: `./start.sh`. If the default port is busy: `java -jar causalqa.jar serve --port 0`.

Results persist in `causalqa-runs`. Save edited plans in **Projects**. Download HTML reports for offline viewing. CLI JSON includes the absolute `reportPath`.

`distribution.json` lists the source commit and SHA-256 of every included file. Release evidence is published separately as **CausalQA-verification.zip**, alongside **SHA256SUMS**. [Source and releases](https://github.com/qa-automation-engineering/CausalQA).

[MIT license](LICENSE) · [Security](SECURITY.md)
