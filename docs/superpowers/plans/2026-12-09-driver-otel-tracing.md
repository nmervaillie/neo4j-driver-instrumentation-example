# Neo4j Driver OTel Tracing Examples Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Runnable examples of the Neo4j Java driver's Micrometer/OTel tracing, spans persisted to local JSONL files, and a CLI to investigate performance from those files, with optional Jaeger UI.

**Architecture:** One Maven module. `Tracing` wires driver -> Micrometer `ObservationRegistry` -> OTel SDK with two span processors: a custom JSONL file exporter (always) and OTLP to Jaeger (opt-in). A picocli CLI reads the JSONL files and aggregates.

**Tech Stack:** Java 25, Maven, neo4j-java-driver 6.5.0 + neo4j-java-driver-observation-micrometer 6.5.0, micrometer-tracing-bridge-otel, OpenTelemetry SDK + OTLP exporter, Jackson, picocli 4.7.7, JUnit 5 (stable release, not the 6.x milestone), docker compose (Neo4j + Jaeger).

**Spec:** `docs/superpowers/specs/2026-12-09-driver-otel-tracing-design.md`

## Global Constraints

- Java 25, already set in `pom.xml` (`maven.compiler.source/target` = 25). Keep it.
- Package root: `org.neo4j.example.testing`.
- Driver and observation module both `6.5.0`; pin every dependency to a released stable version. Use the `opentelemetry-bom` and `micrometer-tracing-bom` imports in `dependencyManagement` (latest at planning time: OTel 1.68.0, micrometer-tracing-bridge-otel 1.8.0).
- CLI and file persistence must not need Docker or network.
- OTLP export is off by default; enabled by env var `OTLP_ENDPOINT` (e.g. `http://localhost:4317`).
- Trace files: `./traces/<run-id>.jsonl`, one JSON object per span per line. Override dir with env var `TRACE_DIR`.
- No wrapper abstractions over driver or OTel API beyond `Tracing`.
- Neo4j from compose at `bolt://localhost:7687`, user `neo4j`, password `password`.
- Commit after each task.

## Review Focus

- Empty or missing `traces/` dir: CLI prints a clear message and exits non-zero, no stack trace.
- A truncated last line in a `.jsonl` file (app killed mid-write): CLI skips it with a warning, keeps the rest.
- Span with no parent, or parent absent from the file (partial export): `trace` shows it as a root, no crash.
- `trace <id>` with unknown id: clear "not found" message, exit non-zero.
- Spans with `null`/missing Cypher attribute (non-query spans) are excluded from `slow`, not grouped under "null".
- App exits without flushing: exporter must flush on JVM shutdown so short examples still write spans.

---

### Task 1: Project skeleton and infrastructure

**Files:**
- Modify: `pom.xml`
- Create: `docker-compose.yml`, `src/main/java/org/neo4j/example/testing/package-info.java` (only if needed to compile; otherwise skip), `.gitignore` entry `traces/`

**Interfaces:**
- Produces: a compiling module with all dependencies from the Tech Stack, and `docker compose up -d` providing Neo4j (bolt 7687, auth `neo4j/password`) and Jaeger all-in-one (UI 16686, OTLP gRPC 4317 enabled).

- [ ] **Step 1: Add dependencies and BOM imports to `pom.xml`.** Add `exec-maven-plugin` so classes run via `mvn exec:java -Dexec.mainClass=...`.
- [ ] **Step 2: Write `docker-compose.yml`** with services `neo4j` (image `neo4j:5`, `NEO4J_AUTH=neo4j/password`, ports 7474/7687, healthcheck) and `jaeger` (image `jaegertracing/all-in-one`, `COLLECTOR_OTLP_ENABLED=true`, ports 16686, 4317).
- [ ] **Step 3: Verify.** Run `mvn -q compile` → exit 0. Run `docker compose up -d` then `docker compose ps` → both services running/healthy; `curl -s localhost:16686` returns HTML.
- [ ] **Step 4: Commit** `chore: project skeleton and compose`.

### Task 2: JSONL span exporter

**Files:**
- Create: `src/main/java/org/neo4j/example/testing/tracing/JsonlSpanExporter.java`
- Test: `src/test/java/org/neo4j/example/testing/tracing/JsonlSpanExporterTest.java`

**Interfaces:**
- Produces: `public final class JsonlSpanExporter implements io.opentelemetry.sdk.trace.export.SpanExporter` with constructor `JsonlSpanExporter(Path file)`. Each exported `SpanData` becomes one line: JSON object with keys `traceId`, `spanId`, `parentSpanId` (null for roots), `name`, `startEpochNanos`, `endEpochNanos`, `durationNanos`, `status` (`OK|ERROR|UNSET`), `statusMessage`, `attributes` (string→string map). Creates parent dirs. `flush()` and `shutdown()` flush the writer. This is the schema the CLI reads (Task 4).

- [ ] **Step 1: Write failing tests** in `JsonlSpanExporterTest`: `writesOneLinePerSpanWithAllFields` (build `SpanData` via `io.opentelemetry.sdk.testing`/in-memory SDK tracer; assert line count and each key, `durationNanos == end - start`); `rootSpanHasNullParent`; `errorStatusIsRecorded`; `createsMissingParentDirectories`.
- [ ] **Step 2: Run** `mvn -q test -Dtest=JsonlSpanExporterTest` → FAIL (class missing).
- [ ] **Step 3: Implement `JsonlSpanExporter`** with Jackson `ObjectMapper`, an append `BufferedWriter`, synchronized `export`.
- [ ] **Step 4: Run tests** → PASS.
- [ ] **Step 5: Commit** `feat: JSONL span exporter`.

### Task 3: Tracing wiring and BasicExample

**Files:**
- Create: `src/main/java/org/neo4j/example/testing/Tracing.java`, `src/main/java/org/neo4j/example/testing/BasicExample.java`

**Interfaces:**
- Consumes: `JsonlSpanExporter(Path)`.
- Produces: `public final class Tracing implements AutoCloseable` with `static Tracing start(String runId)` (reads `TRACE_DIR`, `OTLP_ENDPOINT`), `org.neo4j.driver.Config config()` (has the observation provider set), `io.opentelemetry.api.trace.Tracer tracer()` (for app-level spans in Task 6), `close()` (flush + shutdown SDK; also registered as a JVM shutdown hook), `Path traceFile()`. `BasicExample.main` runs `RETURN 1` and one `MATCH` query, prints the trace file path.

- [ ] **Step 1: Implement `Tracing.start`:** build `SdkTracerProvider` with `BatchSpanProcessor`s (file exporter always, `OtlpGrpcSpanExporter` only when `OTLP_ENDPOINT` set); build `ObservationRegistry`; register the micrometer-tracing OTel bridge handlers (`OtelTracer`, `DefaultTracingObservationHandler`, propagating handler) on it; build `MicrometerObservationProvider.builder(registry).build()` and `Config.builder().withObservationProvider(...)`.
- [ ] **Step 2: Implement `BasicExample`** using `GraphDatabase.driver(uri, AuthTokens.basic(...), tracing.config())`.
- [ ] **Step 3: Verify.** With compose up: `mvn -q exec:java -Dexec.mainClass=org.neo4j.example.testing.BasicExample` → exit 0, prints path; `wc -l` on the file > 0; `grep -c '"name"'` shows driver spans. Record the actual span names and attribute keys the driver emits for session run, transaction, pool acquire and Cypher text (e.g. `jq -r '.name' file | sort | uniq -c`) into a comment block at the top of `Tracing.java`. **Tasks 4 and 5 depend on these real names/keys.**
- [ ] **Step 4: Commit** `feat: tracing wiring and basic example`.

### Task 4: CLI core and `slow` command

**Files:**
- Create: `src/main/java/org/neo4j/example/testing/cli/TraceCli.java` (picocli root, `main`, subcommands), `.../cli/SpanRecord.java`, `.../cli/TraceStore.java`, `.../cli/SlowCommand.java`
- Test: `src/test/java/org/neo4j/example/testing/cli/TraceStoreTest.java`, `SlowCommandTest.java`, fixture `src/test/resources/traces/sample.jsonl`

**Interfaces:**
- Consumes: JSONL schema from Task 2; real Cypher attribute key from Task 3's notes.
- Produces: `record SpanRecord(String traceId, String spanId, String parentSpanId, String name, long startEpochNanos, long endEpochNanos, long durationNanos, String status, String statusMessage, Map<String,String> attributes)`; `TraceStore.load(Path dirOrFile) -> TraceStore` with `List<SpanRecord> spans()`, `List<String> warnings()`; global option `--dir` (default `./traces`, env `TRACE_DIR`) on `TraceCli`; `SlowCommand` options `--top N` (default 10), output grouped by Cypher text: count, p50, p95, max (ms).

- [ ] **Step 1: Write failing tests.** `TraceStoreTest`: `loadsAllFilesInDirectory`, `skipsTruncatedLastLineWithWarning`, `missingDirectoryThrowsClearError`. `SlowCommandTest` against the fixture: `ranksGroupsByMaxDuration`, `computesP50P95` (assert exact values from the fixture), `ignoresSpansWithoutCypher`, `topLimitsRows`.
- [ ] **Step 2: Run** `mvn -q test -Dtest='TraceStoreTest,SlowCommandTest'` → FAIL.
- [ ] **Step 3: Implement** `SpanRecord`, `TraceStore`, `SlowCommand`, `TraceCli` (exit code 1 + stderr message on user errors, no stack trace).
- [ ] **Step 4: Run tests** → PASS.
- [ ] **Step 5: Verify against real data:** run `mvn -q exec:java -Dexec.mainClass=org.neo4j.example.testing.cli.TraceCli -Dexec.args="slow"` after BasicExample; table shows both queries.
- [ ] **Step 6: Commit** `feat: trace CLI core and slow command`.

### Task 5: `trace`, `pool`, `errors` commands

**Files:**
- Create: `.../cli/TraceCommand.java`, `.../cli/PoolCommand.java`, `.../cli/ErrorsCommand.java`
- Test: `.../cli/TraceCommandTest.java`, `PoolCommandTest.java`, `ErrorsCommandTest.java`; extend fixture `sample.jsonl` (add a nested trace, a pool-acquire span, an error span, an orphan span whose parent is missing)

**Interfaces:**
- Consumes: `TraceStore`, `SpanRecord`, `TraceCli` from Task 4; pool span name from Task 3's notes.
- Produces: `trace <id>`: indented tree, each line `name  duration_ms  (+offset_ms from trace start)  [ERROR]`; orphans shown as roots. `pool`: count, p50, p95, max of acquire durations. `errors`: failed spans grouped by status message with count and an example trace id.

- [ ] **Step 1: Write failing tests:** `traceRendersNestedTree`, `traceUnknownIdFailsWithMessage`, `orphanSpanRendersAsRoot`, `poolReportsAcquirePercentiles`, `poolWithNoAcquireSpansSaysSo`, `errorsGroupsByMessage`.
- [ ] **Step 2: Run** targeted tests → FAIL.
- [ ] **Step 3: Implement** the three commands; register in `TraceCli`.
- [ ] **Step 4: Run tests** → PASS; run the full `mvn -q test` → PASS.
- [ ] **Step 5: Commit** `feat: trace, pool, errors commands`.

### Task 6: ParentChild and FullStack examples, README

**Files:**
- Create: `.../ParentChildExample.java`, `.../FullStackExample.java`, `README.md`

**Interfaces:**
- Consumes: `Tracing` (`tracer()`, `config()`, `close()`).
- Produces: runnable `main` classes.

- [ ] **Step 1: Implement `ParentChildExample`:** an app span `checkout` (via `tracing.tracer()`, made current) wraps one session with an explicit transaction running several queries, then a deliberately failing query (caught, recorded). Driver spans must appear as descendants of `checkout`.
- [ ] **Step 2: Implement `FullStackExample`:** loop of ~200 iterations of mixed reads/writes through `executableQuery`/sessions, some artificially slow (e.g. `CALL apoc`-free sleep via a heavy `UNWIND range(...)` query), some failing, a few concurrent threads to exercise the pool.
- [ ] **Step 3: Verify.** Run ParentChild; `TraceCli trace <id>` (id from `slow`/file) shows `checkout` as root with driver spans below it and an `[ERROR]` marker. Run FullStack with `OTLP_ENDPOINT=http://localhost:4317`; Jaeger UI at `localhost:16686` lists the service with traces; `TraceCli slow`, `pool`, `errors` all return data.
- [ ] **Step 4: Write `README.md`:** how to start compose, run each example, run each CLI command (copy-paste), open Jaeger, and one paragraph on what the driver instruments and the unverified Bolt 6.2 server-side behaviour.
- [ ] **Step 5: Commit** `feat: parent/child and full-stack examples, readme`.
