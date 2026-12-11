# SubscriptionFlow — distributed subscription and billing demo

Four separate Java 21 service JVMs own separate PostgreSQL databases. A real Kafka broker carries deterministic workflow messages. The services use transactional inbox/outbox, stable operation identities, bounded local HTTP calls, read-only SQL observation and explicit business oracles.

## Workflows

Creation, renewal, plan upgrade and downgrade with minor-unit proration, declined renewal, recovery, cancellation credit, and compensating reversal following an entitlement rejection. All amounts are synthetic integer minor units. No real money, external notification or production account is involved.

CausalQA observes each operation through REST, four service projections and the broker. Its independent fixture policy specifies exact balances, ordered ledger entries, access status, notifications and event sequences. The acceptance job compares two clean environments and a separate controlled proration-error fixture. It permits the clean control and must block the regression. A test failure or missing observation is not a successful detection.

## Verification

Run the repository's **SubscriptionFlow distributed acceptance** workflow on a fresh GitHub-hosted runner. The workflow builds the real native CausalQA package and launches three isolated temporary Compose projects sequentially. The runner only uses its own containers, networks and volumes, and removes them after each execution. No external targets are accepted.

The resulting JSON and HTML evidence is retained by the workflow. See the run results for actual acceptance, not this source description.
