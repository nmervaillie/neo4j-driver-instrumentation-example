# Compatibility

| | |
|---|---|
| Driver | **6.x only.** The observation modules were first published as `6.0.0-beta01`; there is no 5.x equivalent. |
| Tested | `6.0.5` and `6.5.0` (the default). Both emit identical spans for the examples: same span names, same `db.query.text`. |
| Not tested | `6.0.0` to `6.0.4`, `6.1.0`, `6.2.x`, `6.3.0`, `6.4.0`. All are published, and the same API is expected, but I did not run them. |
| Java | 17 or newer. The project compiles with `--release 17`. Driver 6.5.0 itself targets 17. Tests and examples were run on JDK 17 and 25. |
| Server | Tested against `neo4j:5` (Bolt 5.8). Other servers were not tried. |

## Things to know when you pick a version

- **Keep the two driver artifacts on the same version.** `neo4j-java-driver` and
  `neo4j-java-driver-observation-micrometer` are released together. Both use the root `pom.xml` property
  `neo4j-driver.version`. To try another version without editing anything:
  `mvn -Dneo4j-driver.version=6.0.5 test`, and the same flag with `-pl examples -am compile exec:java -Dexec.mainClass=...`
  to run an example.
- **The observation API is a preview.** `MicrometerObservationProvider` is annotated `@Preview(name = "Observability")`, so
  it can change in a minor release. Re-check after upgrading.
- **The CLI depends on observed names, not documented ones.** `pool` reads `connection wait` spans, and `slow`, `trace` and
  `errors` read the `db.query.text` attribute. These were observed in 6.0.5 and 6.5.0. The driver's span reference is
  generated at build time and is not in its repository, so a new driver version could rename them. If a command returns
  nothing after an upgrade, look at the span names in a trace file (`jq -r .name traces/*.jsonl | sort | uniq -c`).
- **Other libraries are pinned in the root `pom.xml`:** `micrometer-tracing` 1.8.0 (bridge to OpenTelemetry) and
  OpenTelemetry 1.68.0. The driver's observation module itself builds against `micrometer-observation` 1.18.0.

## Bolt 6.2 trace context (not exercised)

Bolt 6.2 can send the W3C trace context to the server. `6.5.0` bundles `neo4j-bolt-connection` 12.3.0, the version that
added the support to the driver (PR #1812); `6.0.5` bundles 11.0.1. `Tracing` registers the W3C propagating handlers for
it, and the server also has to speak Bolt 6.2. The `neo4j:5` server in `docker-compose.yml` negotiates Bolt 5.8 (see
`network.protocol.version` on `bolt exchange` spans), so this path is not exercised here, and whether a server turns it
into spans is not verified.
