# Neo4j Java driver tracing examples: design

## Intent and why
Show what the Neo4j Java driver's built-in observation support makes possible, and give a way to investigate behavior and performance problems from stored traces. Audience: the repo owner, then customers and colleagues who want a reference setup.

## Facts established (driver 6.5.0, checked against Maven Central jars)
- `Config.builder().withObservationProvider(ObservationProvider)` enables it.
- Implementation: `org.neo4j.driver:neo4j-java-driver-observation-micrometer`, entry point `MicrometerObservationProvider.builder(ObservationRegistry)`. It depends on `micrometer-observation`, which is not OTel itself.
- OTel path: `ObservationRegistry` -> `micrometer-tracing-bridge-otel` -> OTel SDK -> exporters.
- Observation points: session run/execute/close; transaction begin/run/commit/rollback/close; result peek/next/single/list/records/consume; connection pool create/close and pooled connection create/pending/in-use/close; Bolt exchange, Bolt handle, HTTP exchange.
- Bolt 6.2 can send W3C Trace Context to the server (PR #1812). Whether the server records spans from it is not verified.
- Nothing is persisted by default. Spans live in memory until an exporter writes them.

## Goals
1. Runnable examples of the integration, from minimal to full stack.
2. Spans persisted as local files on the application side, so traces can be analysed after the run.
3. A CLI (required) to investigate behavior and performance from those files.
4. A UI (nice to have) via Jaeger. Optional: everything else works without it.

## Non-goals
- Driver metrics module (`neo4j-java-driver-observation-metrics`). Out of scope by the user's decision.
- A custom UI.
- Production hardening (sampling policy, file rotation, retention).
- Server-side tracing.

## Anti-goals
- The CLI must not need Docker, Jaeger, or network access.
- No wrapper abstractions over the driver or OTel API. Examples show the real wiring.

## Constraints
- Java 25 (already set in `pom.xml`), Maven, empty `src/`.
- Dependency versions pinned to released versions, driver 6.5.0.

## Approaches considered
- A. Local files + own CLI only. Simple, no UI.
- B. OTel Collector + off-the-shelf tools (`otel-tui`, `jq`). Least code, but needs Docker and is not tailored to the driver.
- **C (chosen by the user).** A, plus a second exporter to Jaeger for the UI. Chosen because the CLI and files work alone, and Jaeger is an add-on.

## Design
Single Maven module, packages under `org.neo4j.example.testing`.

**Shared setup (`Tracing`):** builds the OTel SDK with a `BatchSpanProcessor` per exporter, a Micrometer `ObservationRegistry` with the OTel tracing bridge handlers, and returns a `Config` with the observation provider. Two exporters:
- File exporter: one JSON object per span per line in `./traces/<run>.jsonl`. Fields at least: trace id, span id, parent id, name, start/end time, duration, status, and all attributes (Cypher text, database, etc.).
- OTLP exporter to `localhost:4317` (Jaeger). Enabled by flag/env var, off by default so examples run without Docker.

**Examples (runnable `main` classes):**
1. `BasicExample`: one query, spans written to file/console.
2. `ParentChildExample`: an app-level span wraps a session and an explicit transaction with several queries, and a failing query. Shows nesting, pool acquire, errors.
3. `FullStackExample`: a small workload (loop of mixed reads/writes, some slow, some failing) with OTLP on, to produce a realistic trace set and show it in Jaeger.

**CLI (picocli, same module, `tracecli`):** reads `./traces/*.jsonl` (path option).
- `slow [--top N]`: slowest queries, with count and p50/p95/max grouped by Cypher text.
- `trace <id>`: span tree with timings and gaps.
- `pool`: connection acquire wait stats.
- `errors`: failed spans grouped by message.

**Infra:** `docker-compose.yml` with Neo4j and Jaeger (OTLP enabled). Used by examples 2 and 3 for the database; Jaeger only for the UI.

## Decided by the user
- Local file persistence on the app side.
- CLI required, UI optional, Approach C, no metrics module.

## My calls (change if you disagree)
- Single module, picocli for the CLI.
- JSON-lines file format, written by a small custom `SpanExporter`, instead of a Collector.
- Jaeger as the UI, OTLP export off by default.
- Examples need a running Neo4j (docker compose). No embedded database.

## Left to the builder
- Exact OTel SDK / Micrometer tracing artifact versions (use latest stable, pin them).
- Exact JSON field naming, as long as the CLI reads what the exporter writes.
- Whether the CLI is run via `exec:java` or a shaded jar.
- Test approach: a unit test for the CLI aggregation on a fixture file; examples verified by running them.
