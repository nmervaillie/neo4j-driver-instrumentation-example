# Configuration

The environment variables are listed in the [README](../README.md#configuration). An invalid value for any of them (not a
positive integer where a number is expected) disables tracing with a warning, like any other setup failure.

Programmatic form, instead of environment variables:

```java
Tracing.start(runId, traceDir, otlpEndpoint, slowThreshold, new JsonlSpanExporter.Rotation(maxBytes, maxFiles));
```

Shorter overloads without the last arguments exist. `slowThreshold` is a `Duration` (null keeps everything).

## What the driver emits

`session execute|run|close`, `transaction begin|run|commit|close`, `connection wait` (pool acquire),
`connection create|use`, `connection pool create|close`, `bolt handle`, `bolt exchange`.

Cypher text is recorded as `db.query.text` because the provider is built with `alwaysIncludeQuery(true)`. Parameters are
**not** recorded (`includeQueryParameters` is off). Query text can still contain sensitive literals.

## File rotation and retention

The active file `<run>.jsonl` is compressed to `<run>.<yyyyMMdd-HHmmss-SSS>.jsonl.zip` once it reaches
`TRACE_MAX_FILE_MB`, and a new `<run>.jsonl` starts.

- Rotation happens between batches of spans: a line is never split, and a file can exceed the limit by up to one batch.
- Retention counts every `*.jsonl` and `*.jsonl.zip` in the directory, **from all runs**, and deletes the oldest by
  modification time, at startup and after each rotation. The active file is never deleted. Other file types are left alone.
- If compression fails, the data is kept as an uncompressed rotated `.jsonl` file instead of being lost.
- The CLI reads the zip files transparently. A corrupt archive is skipped with a warning.

## Only keep slow queries (`TRACE_SLOW_MS`)

```bash
TRACE_SLOW_MS=100 bin/run-example full-stack
```

Neither the driver nor OpenTelemetry can filter on duration up front (a span's duration is unknown when it starts), so
`SlowTraceFilteringExporter` buffers each trace until its local root ends. A trace is exported **complete** (pool waits,
Bolt exchanges and all) if it contains a span with `db.query.text` lasting at least the threshold, and dropped otherwise.
It applies to both the file and the OTLP exporter.

- A slow root span with only fast queries is dropped: the rule is about queries, not requests.
- A span that ends after its trace was already dropped follows that decision, except a slow query span, which is always
  kept (it then appears without its siblings).
- Traces whose root never ends are decided after 60 s, when more than 10,000 are buffered, and at shutdown.
- The driver still creates and times every span, so this saves file and Jaeger volume, not CPU.
- The CLI only sees what was kept, so `slow` counts and percentiles, and `pool` stats, describe the slow traces only.

## Failure behavior

If setup fails (unwritable `TRACE_DIR`, malformed `OTLP_ENDPOINT`, invalid setting), `Tracing.start` logs a warning and
returns a no-op `Tracing`: the application runs untraced and `tracing.traceFile()` is empty. An unreachable Jaeger is not
a setup failure; file export keeps working and OTLP errors are logged in the background.

## Known limits

- Spans are flushed on normal exit and by a JVM shutdown hook, but Ctrl-C while worker threads still run can lose their
  last spans.
- The file exporter queues up to 65,536 spans before dropping.
- `session close` spans are separate root traces, so `trace <id>` for a query does not show them.
