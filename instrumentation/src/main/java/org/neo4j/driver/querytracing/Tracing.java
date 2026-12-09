package org.neo4j.driver.querytracing;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.neo4j.driver.observation.micrometer.MicrometerObservationProvider;
import org.neo4j.driver.querytracing.tracing.JsonlSpanExporter;
import org.neo4j.driver.querytracing.tracing.JsonlSpanExporter.Rotation;
import org.neo4j.driver.querytracing.tracing.SlowTraceFilteringExporter;

/*
 * Observed span names (driver 6.5.0, from a real run) and attributes:
 *   session execute|close        neo4j.session.mode, neo4j.session.type
 *   transaction run              db.query.text (needs alwaysIncludeQuery(true)), neo4j.transaction.type
 *   connection wait              pool acquire; db.client.connection.pool.name
 *   connection create|use        db.client.connection.pool.name
 *   connection pool create|close db.client.connection.pool.name
 *   bolt exchange                neo4j.bolt.messages e.g. "[BEGIN, RUN, PULL]", server.address, network.protocol.version
 *   bolt handle                  neo4j.bolt.messages
 * Cypher parameters are only recorded with includeQueryParameters(true); left off (may hold sensitive data).
 */
/**
 * Wires the Neo4j driver to OpenTelemetry via Micrometer Observation.
 * Spans always go to ./traces/&lt;runId&gt;.jsonl (TRACE_DIR overrides); OTLP/gRPC export
 * to Jaeger is enabled when OTLP_ENDPOINT is set.
 *
 * <p>Tracing must never take the application down: if setup fails, {@link #start} logs a warning and
 * returns a no-op instance that the driver and application code can use unchanged.
 */
public final class Tracing implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(Tracing.class.getName());
    private static final String NAME = "neo4j-driver-example";

    private final SdkTracerProvider provider; // null for the no-op instance
    private final Tracer tracer;
    private final MicrometerObservationProvider observationProvider;
    private final Path traceFile; // null for the no-op instance
    private final AtomicBoolean closed = new AtomicBoolean();

    private Tracing(SdkTracerProvider provider, Tracer tracer, MicrometerObservationProvider observationProvider, Path traceFile) {
        this.provider = provider;
        this.tracer = tracer;
        this.observationProvider = observationProvider;
        this.traceFile = traceFile;
    }

    /**
     * Starts tracing using env TRACE_DIR (default ./traces), OTLP_ENDPOINT (default: no OTLP export) and
     * TRACE_SLOW_MS (default: export every trace), TRACE_MAX_FILE_MB (default 20) and TRACE_MAX_FILES (default 50).
     */
    public static Tracing start(String runId) {
        Duration slowThreshold;
        Rotation rotation;
        try {
            slowThreshold = parseSlowThreshold(System.getenv("TRACE_SLOW_MS"));
            rotation = Rotation.parse(System.getenv("TRACE_MAX_FILE_MB"), System.getenv("TRACE_MAX_FILES"));
        } catch (IllegalArgumentException e) {
            LOG.log(System.Logger.Level.WARNING, "Tracing disabled, setup failed: " + e, e);
            return noop();
        }
        return start(runId, Path.of(env("TRACE_DIR", "traces")), System.getenv("OTLP_ENDPOINT"), slowThreshold, rotation);
    }

    public static Tracing start(String runId, Path traceDir, String otlpEndpoint) {
        return start(runId, traceDir, otlpEndpoint, null);
    }

    /**
     * @param otlpEndpoint OTLP/gRPC endpoint such as http://localhost:4317, or null/blank for file export only
     * @param slowThreshold if set, only traces containing a query (a span with {@code db.query.text}) that took at
     *     least this long are exported; see {@link SlowTraceFilteringExporter}. Null exports every trace.
     */
    public static Tracing start(String runId, Path traceDir, String otlpEndpoint, Duration slowThreshold) {
        return start(runId, traceDir, otlpEndpoint, slowThreshold, Rotation.DEFAULT);
    }

    /** @param rotation size and file-count limits for the trace files in {@code traceDir} */
    public static Tracing start(
            String runId, Path traceDir, String otlpEndpoint, Duration slowThreshold, Rotation rotation) {
        var exporters = new ArrayList<SpanExporter>();
        SdkTracerProvider provider = null;
        try {
            Path traceFile = traceDir.resolve(runId + ".jsonl");
            exporters.add(new JsonlSpanExporter(traceFile, rotation));
            if (otlpEndpoint != null && !otlpEndpoint.isBlank()) {
                exporters.add(OtlpGrpcSpanExporter.builder().setEndpoint(otlpEndpoint).build());
            }
            var providerBuilder = SdkTracerProvider.builder()
                    .setResource(Resource.getDefault().merge(Resource.create(
                            Attributes.of(AttributeKey.stringKey("service.name"), NAME))));
            for (var exporter : exporters) {
                // the file exporter can see tens of thousands of spans in a busy run, so give it a big queue
                SpanExporter target =
                        slowThreshold == null ? exporter : new SlowTraceFilteringExporter(exporter, slowThreshold);
                providerBuilder.addSpanProcessor(BatchSpanProcessor.builder(target)
                        .setMaxQueueSize(exporter instanceof JsonlSpanExporter ? 65_536 : 2_048)
                        .build());
            }
            provider = providerBuilder.build();
            var otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
            Tracer otelTracer = otel.getTracer(NAME);

            var registry = ObservationRegistry.create();
            var micrometerTracer = new OtelTracer(otelTracer, new OtelCurrentTraceContext(), event -> {});
            var propagator = new OtelPropagator(ContextPropagators.create(W3CTraceContextPropagator.getInstance()), otelTracer);
            registry.observationConfig().observationHandler(new ObservationHandler.FirstMatchingCompositeObservationHandler(
                    new PropagatingSenderTracingObservationHandler<>(micrometerTracer, propagator),
                    new PropagatingReceiverTracingObservationHandler<>(micrometerTracer, propagator),
                    new DefaultTracingObservationHandler(micrometerTracer)));

            var observationProvider =
                    MicrometerObservationProvider.builder(registry).alwaysIncludeQuery(true).build();

            var tracing = new Tracing(provider, otelTracer, observationProvider, traceFile);
            Runtime.getRuntime().addShutdownHook(new Thread(tracing::close));
            return tracing;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Tracing disabled, setup failed: " + e, e);
            if (provider != null) {
                provider.close(); // also shuts down the exporters
            } else {
                exporters.forEach(SpanExporter::shutdown);
            }
            return noop();
        }
    }

    /** Parses TRACE_SLOW_MS: null/blank means no filtering, otherwise a positive number of milliseconds. */
    static Duration parseSlowThreshold(String millis) {
        if (millis == null || millis.isBlank()) {
            return null;
        }
        try {
            long ms = Long.parseLong(millis.trim());
            if (ms > 0) {
                return Duration.ofMillis(ms);
            }
        } catch (NumberFormatException ignored) {
            // falls through to the error below
        }
        throw new IllegalArgumentException("TRACE_SLOW_MS must be a positive number of milliseconds, was '" + millis + "'");
    }

    private static Tracing noop() {
        return new Tracing(
                null,
                TracerProvider.noop().get(NAME),
                MicrometerObservationProvider.builder(ObservationRegistry.NOOP).build(),
                null);
    }

    /** Pass to {@code Config.builder().withObservationProvider(...)} to trace a driver instance. */
    public MicrometerObservationProvider observationProvider() {
        return observationProvider;
    }

    /** For application-level spans that driver spans should nest under. */
    public Tracer tracer() {
        return tracer;
    }

    /** The JSONL file spans are written to; empty if tracing is disabled. */
    public Optional<Path> traceFile() {
        return Optional.ofNullable(traceFile);
    }

    @Override
    public void close() {
        if (provider != null && closed.compareAndSet(false, true)) {
            provider.close();
        }
    }

    public static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
