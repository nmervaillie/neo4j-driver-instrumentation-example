# Neo4j Java driver: OpenTelemetry tracing examples

Trace what the Neo4j Java driver (6.x) does: store its spans as local JSON-lines files and investigate performance
problems from them with a CLI. Jaeger is an optional UI.

Requirements: Java 17 or newer, Maven, Neo4j Java driver 6.x ([compatibility](docs/compatibility.md)), and Docker for the
example database and Jaeger (the CLI needs neither).

## Quick start

```bash
docker compose up -d                  # Neo4j on bolt://localhost:17687 (neo4j/password), Jaeger on :16686
bin/run-example basic                 # two queries
bin/run-example parent-child          # an app span wrapping a transaction and a failing query
bin/run-example full-stack --otlp     # 200 mixed queries from 8 threads; --otlp also sends spans to Jaeger
bin/tracecli slow --top 5             # then investigate: slow | trace <id> | pool | errors
```

With `--otlp`, open http://localhost:16686 and pick the service `neo4j-driver-example`.

## Layout

- `instrumentation/`: the reusable part: `Tracing` (driver to Micrometer to OpenTelemetry wiring), the JSONL file
  exporter, and the trace CLI.
- `examples/`: `BasicExample`, `ParentChildExample`, `FullStackExample`. Not needed to use the module.
- `bin/run-example` runs an example. `bin/tracecli` runs the CLI from a jar that is built on first use and rebuilt when
  sources change.
- `docker-compose.yml`: Neo4j 5 and Jaeger. `mvn test` runs the tests. `docs/superpowers/` holds the original design
  and plan (history).

## Using it in your own code

The driver has no OpenTelemetry dependency. It publishes *observations* through Micrometer
(`neo4j-java-driver-observation-micrometer`). `Tracing` bridges them to the OpenTelemetry SDK and writes every span to
`traces/<run>.jsonl`, and optionally also sends them to an OTLP endpoint such as Jaeger.

Tracing setup stays in `main`; the code that talks to Neo4j does not know about it. This is `BasicExample`:

```java
public static void main(String[] args) {
    // Observability: start tracing and give its observation provider to the driver config.
    Tracing tracing = Tracing.start("basic-" + System.currentTimeMillis());   // never throws
    try {
        Config config = Config.builder().withObservationProvider(tracing.observationProvider()).build();
        run(config);
        tracing.traceFile().ifPresent(file -> System.out.println("trace file: " + file));
    } finally {
        tracing.close();   // flushes spans to the file (also done by a JVM shutdown hook)
    }
}

/** Neo4j only: nothing here knows about tracing. */
private static void run(Config config) {
    try (Driver driver = GraphDatabase.driver(uri, AuthTokens.basic(user, password), config)) {
        driver.executableQuery("RETURN 1 AS n").execute();
        driver.executableQuery("MATCH (n) RETURN count(n) AS c").execute();
    }
}
```

Every driver call in `run` is traced: sessions, transactions, pool waits and Bolt exchanges, with the Cypher text in the
`db.query.text` attribute of the query spans. Parameters are not recorded. Query text can still contain sensitive
literals, so think before enabling this in production.

To make driver spans nest under a span of your own (see `ParentChildExample`), make it current around the driver calls:

```java
Span span = tracing.tracer().spanBuilder("checkout").startSpan();
try (Scope scope = span.makeCurrent()) {
    run(config);   // driver spans created here become children of "checkout"
} finally {
    span.end();
}
```

Tracing never takes the application down: if setup fails (for example an unwritable trace directory), `Tracing.start`
logs a warning and returns a no-op `Tracing`, and the application runs untraced.

## Investigate with the CLI

`bin/tracecli <command>` reads the trace files in `TRACE_DIR` (see below), or `--dir <dir|file>`. It also reads the
rotated `.zip` files. The outputs below come from `bin/run-example parent-child` followed by `full-stack`.

**`slow`**: groups spans by Cypher text and ranks the groups by their slowest run (milliseconds).

```
$ bin/tracecli slow --top 5
 COUNT    P50(ms)    P95(ms)    MAX(ms)  QUERY
    21        2.1        6.7       10.6  THIS IS NOT CYPHER
     1       10.0       10.0       10.0  CREATE (:Order {id: $id})
   100        0.9        1.7        7.9  MATCH (i:Item) RETURN count(i) AS c
    60        1.1        3.7        5.4  CREATE (:Item {n: $n})
     1        4.1        4.1        4.1  MATCH (o:Order) RETURN count(o) AS c
```

**`pool`**: how long callers waited for a pooled connection (`connection wait` spans). The full-stack example uses a pool
of 2 connections and 8 threads, so the waits show.

```
$ bin/tracecli pool
 COUNT    P50(ms)    P95(ms)    MAX(ms)
   202       17.4       44.5      130.9
```

**`errors`**: failed spans grouped by message, with a trace to look at next. It counts every failed span, so one failing
query shows several (session, transaction, bolt). The message is cut here for the README.

```
$ bin/tracecli errors
 COUNT  EXAMPLE_TRACE                     MESSAGE
    83  dc2b1a8eab22ea86fa248c14f11d3488  Invalid input 'THIS': expected 'FOREACH', 'ALTER', 'ORDER BY', ...
     1  749b12f259a4a02a4a985e719ea57961  checkout query failed
```

**`trace <id>`**: one trace as a tree (a unique id prefix is enough). `+` is the offset from the trace start, `gap` the
idle time before the span (shown from 1 ms), `[ERROR]` marks failed spans, the Cypher text is in brackets. Abridged:

```
$ bin/tracecli trace 749b12f2
checkout  139.7ms (+0.0ms) [ERROR]
  transaction begin  90.5ms (+2.4ms) gap 2.4ms
    connection wait  86.1ms (+5.1ms) gap 2.7ms
    connection create  79.5ms (+6.5ms)
    ...
  transaction run [CREATE (:Order {id: $id})]  10.0ms (+93.8ms)
    bolt handle  10.4ms (+96.0ms) gap 2.2ms
      bolt exchange  10.3ms (+96.1ms)
  ...
  session run [THIS IS NOT CYPHER]  10.6ms (+128.1ms) [ERROR]
    connection wait  2.1ms (+128.3ms)
    bolt handle  5.3ms (+131.1ms) [ERROR]
      bolt exchange  5.2ms (+131.3ms) [ERROR]
  ...
```

The first `transaction begin` took 90 ms because it waited for the pool and opened the first connection; the later
queries took 4 to 10 ms each. User errors (missing directory, unknown trace id, empty files) print one line and exit 1.
Unreadable lines, such as one cut short when an application was killed, are skipped with a warning.

## Configuration

Environment variables, read by `Tracing.start(runId)`, the scripts and the CLI. Details, programmatic forms and edge cases:
[docs/configuration.md](docs/configuration.md).

| Variable | Default | Meaning |
|---|---|---|
| `TRACE_DIR` | `traces` (the scripts use `<repo>/traces`) | Where trace files are written and read. |
| `OTLP_ENDPOINT` | unset | e.g. `http://localhost:4317`: also export to Jaeger. `bin/run-example --otlp` sets it. |
| `TRACE_SLOW_MS` | unset (keep everything) | Only keep traces containing a query that took at least this many ms. |
| `TRACE_MAX_FILE_MB` | `20` | Rotate (zip) the active trace file at this size. |
| `TRACE_MAX_FILES` | `50` | Keep at most this many trace files in `TRACE_DIR`. |
| `NEO4J_URI` | `bolt://localhost:17687` | Examples only. |

More: [driver and Java compatibility](docs/compatibility.md), [known limits](docs/configuration.md#known-limits).
