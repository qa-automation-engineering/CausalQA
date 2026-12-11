# User-defined distributed workflows

[Main guide](guide.md) · [Acceptance and limits](acceptance.md)

## First workflow

Create a scenario, policy and two separate environment files. The example uses two already running applications with synthetic data; their DELETE endpoint must perform the stated compensation.

```json
{"schemaVersion":2,"name":"refund-workflow","seed":42,"steps":[
  {"id":"create","component":"orders","depends":[],"method":"POST","path":"/orders","body":{"units":1,"price":1000},"capture":{"id":{"path":"/body/id","type":"STRING"}},"cleanup":{"method":"DELETE","path":"/orders/{create.id}"}},
  {"id":"read","component":"ledger","depends":["create"],"method":"GET","path":"/orders/{create.id}"}
]}
```

Minimal policy:

```json
{"schemaVersion":1,"normalization":{},"invariants":[]}
```

Separate baseline and candidate environment documents:

```json
{"version":"baseline-commit","baseUri":"http://127.0.0.1:18791"}
```

```json
{"version":"candidate-commit","baseUri":"http://127.0.0.1:18792"}
```

```sh
java -jar causalqa.jar workflow --scenario workflow.json --policy policy.json --baseline baseline.json --candidate candidate.json --confirm owned-test-lab --store runs
```

In the browser select **Environments → User workflow**, enter the environment documents, confirm ownership and edit **Scenario & policy**. Save the plan under **Projects**, then run from **Comparison**. Environment credentials are configured separately from stored projects. Scenario and policy editors transport raw JSON text so exact decimals survive the browser round-trip.

## Dependencies and captured values

`depends` declares the DAG. Each captured reference must point to a declared ancestor. Capture paths address the observation, for example `/body/id`. Types are STRING, INTEGER, NUMBER, BOOLEAN, OBJECT and ARRAY. A body value `{"ref":"create.id"}` is substituted as its original JSON type; path `{create.id}` is encoded as one scalar path segment.

`when` and `require` accept `{"ref":"create.id","equals":"expected"}`. A false `when` produces an explicit skipped observation; a failed requirement blocks execution. `await` specifies a JSON-pointer `path`, expected `equals`, `attempts` and `intervalMs`. Polling is limited to read operations. `responseSchema` validates the observed body using the supported JSON Schema subset. Unsupported rules are rejected before execution.

Compensations run in reverse order and are recorded. They are bounded and may fail, which remains visible as incomplete evidence. Cross-environment resources must be separate.

## Native connections

A workflow step chooses `protocol`, a named `connection` and a typed `operation`. Connections belong to environment documents. These examples show one connection each; combine them under `connections` for a multi-protocol journey.

PostgreSQL environment:

```json
{"version":"baseline","connections":{"ledger":{"protocol":"SQL","port":15432,"database":"baseline_lab","user":"causalqa_reader","passwordEnv":"CAUSALQA_READER_PASSWORD","queries":{"refund":"SELECT amount,state FROM refunds WHERE order_id = ?"}}}}
```

SQL step:

```json
{"id":"refund","component":"ledger","depends":[],"protocol":"SQL","connection":"ledger","operation":{"query":"refund","parameters":["owned-order"]}}
```

Provision a SELECT-only reader separately. The client also uses a read-only transaction, deadlines and row/byte bounds. SQL statements are named approved projections; scenario files never provide new SQL.

Kafka environment and step:

```json
{"version":"baseline","connections":{"events":{"protocol":"KAFKA","port":19092,"topic":"baseline-owned-events","normalizeOffsets":true,"maxRecords":100}}}
```

```json
{"id":"events","component":"event-bus","depends":[],"protocol":"KAFKA","connection":"events","operation":{"key":"owned-order","minRecords":1}}
```

Kafka reads an explicit bounded partition snapshot and commits no consumer offsets. Physical topics remain provenance. `normalizeOffsets` is explicit because offsets can legitimately differ between isolated environments.

Unary protobuf gRPC environment and step:

```json
{"version":"baseline","connections":{"ledger":{"protocol":"GRPC","port":19090,"descriptor":"contracts/ledger.pb"}}}
```

```json
{"id":"rpc","component":"ledger","depends":[],"protocol":"GRPC","connection":"ledger","operation":{"service":"lab.Ledger","method":"Get","request":{"id":"owned-order"}}}
```

Generate the descriptor with its imports, for example `protoc --include_imports --descriptor_set_out=contracts/ledger.pb ledger.proto`. Descriptors are hashed when the environment is compiled and checked before use. Streaming RPC and requests with incompatible field types are rejected. Numeric protobuf values are preserved exactly.

## OpenAPI response contracts

```sh
java -jar causalqa.jar import-openapi --contract openapi.yaml --operation readOrder --status 200 --out response-schema.json
```

Copy the imported schema into the relevant step's `responseSchema`. Import selects one OpenAPI 3.1 operation/status and application/json response; server URLs do not become execution destinations. Only reachable local components are included. Unknown validation keywords, remote references and recursive definitions fail validation.

## Minimization

Provide explicit HTTP `reset` operations in both environment documents. Each trial resets both environments before execution. Mark removable diagnostic steps `required:false`; dependency closure is retained. The final reduction is separately replayed and its signature verified.

```sh
java -jar causalqa.jar minimize-workflow --scenario workflow.json --policy policy.json --baseline baseline.json --candidate candidate.json --confirm owned-test-lab --signature observed-signature --out reduced.json --store runs
```

Use a signature actually reported by the comparison. A shorter scenario without the same freshly reproduced signature is not accepted as a successful reduction.

## Stored evidence

A bundle contains the scenario, policy, observations, lifecycle provenance, comparison and offline reports with hashes. Reads verify the bundle and recompute its decision. SQLite is a durable catalog, not an authority that bypasses bundle verification. Cancellation, interrupted jobs and unavailable observations never become a successful release decision.
