package org.neo4j.driver.querytracing.tracing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Appends one JSON object per finished span to a file (JSON lines). The schema is read by the CLI.
 *
 * <p>Rotation: once the active file {@code <name>.jsonl} reaches {@link Rotation#maxBytes()}, it is compressed to
 * {@code <name>.<timestamp>.jsonl.zip} and a new active file is started. Rotation happens between batches, so a
 * line is never split and a file can exceed the limit by up to one batch.
 *
 * <p>Retention: at most {@link Rotation#maxFiles()} files ({@code *.jsonl} and {@code *.jsonl.zip}, from any run)
 * are kept in the directory. The oldest by modification time are deleted, at startup and after each rotation. The
 * active file is never deleted. Other file types in the directory are left alone.
 */
public final class JsonlSpanExporter implements SpanExporter {

    /** Size and count limits. */
    public record Rotation(long maxBytes, int maxFiles) {

        public static final Rotation DEFAULT = new Rotation(20L * 1024 * 1024, 50);

        public Rotation {
            if (maxBytes < 1) {
                throw new IllegalArgumentException("maxBytes must be at least 1, was " + maxBytes);
            }
            if (maxFiles < 1) {
                throw new IllegalArgumentException("maxFiles must be at least 1, was " + maxFiles);
            }
        }

        /** Parses TRACE_MAX_FILE_MB and TRACE_MAX_FILES values; null/blank means the default. */
        public static Rotation parse(String maxFileMb, String maxFiles) {
            long mb = positive("TRACE_MAX_FILE_MB", maxFileMb, DEFAULT.maxBytes() / (1024 * 1024));
            long files = positive("TRACE_MAX_FILES", maxFiles, DEFAULT.maxFiles());
            return new Rotation(mb * 1024 * 1024, Math.toIntExact(Math.min(files, Integer.MAX_VALUE)));
        }

        private static long positive(String name, String value, long fallback) {
            if (value == null || value.isBlank()) {
                return fallback;
            }
            try {
                long n = Long.parseLong(value.trim());
                if (n > 0) {
                    return n;
                }
            } catch (NumberFormatException ignored) {
                // falls through to the error below
            }
            throw new IllegalArgumentException(name + " must be a positive integer, was '" + value + "'");
        }
    }

    private static final System.Logger LOG = System.getLogger(JsonlSpanExporter.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final String PLAIN = ".jsonl";
    private static final String ZIPPED = ".jsonl.zip";

    private final Path file;
    private final Rotation rotation;
    private BufferedWriter writer;
    private long size;

    public JsonlSpanExporter(Path file) {
        this(file, Rotation.DEFAULT);
    }

    public JsonlSpanExporter(Path file, Rotation rotation) {
        this.file = file;
        this.rotation = rotation;
        try {
            open();
            enforceRetention();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void open() throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        size = Files.exists(file) ? Files.size(file) : 0;
        writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @Override
    public synchronized CompletableResultCode export(Collection<SpanData> spans) {
        try {
            if (writer == null) {
                open(); // a previous rotation failed half way
            }
            for (SpanData span : spans) {
                String line = MAPPER.writeValueAsString(toJson(span));
                writer.write(line);
                writer.newLine();
                size += line.getBytes(StandardCharsets.UTF_8).length + 1;
            }
            writer.flush();
            if (size >= rotation.maxBytes()) {
                rotate();
            }
            return CompletableResultCode.ofSuccess();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "Writing spans to " + file + " failed: " + e, e);
            return CompletableResultCode.ofFailure();
        }
    }

    private void rotate() throws IOException {
        writer.close();
        writer = null; // reopened by the next export if anything below fails
        Path rotated = uniqueRotatedName();
        try {
            compress(file, rotated);
            Files.delete(file);
        } catch (IOException e) {
            // keep the data: fall back to an uncompressed rotated file
            LOG.log(System.Logger.Level.WARNING, "Compressing " + file + " failed, keeping it uncompressed: " + e, e);
            Files.deleteIfExists(rotated);
            Files.move(file, withSuffix(rotated, PLAIN, ZIPPED), StandardCopyOption.ATOMIC_MOVE);
        }
        open();
        enforceRetention();
    }

    private Path uniqueRotatedName() {
        String base = baseName();
        String stamp = LocalDateTime.now().format(STAMP);
        Path candidate = file.resolveSibling(base + "." + stamp + ZIPPED);
        for (int n = 1; Files.exists(candidate) || Files.exists(withSuffix(candidate, PLAIN, ZIPPED)); n++) {
            candidate = file.resolveSibling(base + "." + stamp + "-" + n + ZIPPED);
        }
        return candidate;
    }

    private String baseName() {
        String name = file.getFileName().toString();
        return name.endsWith(PLAIN) ? name.substring(0, name.length() - PLAIN.length()) : name;
    }

    private static Path withSuffix(Path path, String newSuffix, String oldSuffix) {
        String name = path.getFileName().toString();
        return path.resolveSibling(name.substring(0, name.length() - oldSuffix.length()) + newSuffix);
    }

    /** Writes to a temp file first, so a crash never leaves a half-written .zip that the CLI would choke on. */
    private void compress(Path source, Path zip) throws IOException {
        Path tmp = zip.resolveSibling(zip.getFileName() + ".tmp");
        try (var out = new ZipOutputStream(Files.newOutputStream(tmp))) {
            out.putNextEntry(new ZipEntry(source.getFileName().toString()));
            Files.copy(source, out);
            out.closeEntry();
        } catch (IOException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        Files.move(tmp, zip, StandardCopyOption.ATOMIC_MOVE);
    }

    private void enforceRetention() throws IOException {
        List<Path> candidates;
        try (Stream<Path> s = Files.list(file.toAbsolutePath().getParent())) {
            candidates = s.filter(p -> {
                        String n = p.getFileName().toString();
                        return (n.endsWith(PLAIN) || n.endsWith(ZIPPED)) && !p.equals(file.toAbsolutePath());
                    })
                    .sorted(Comparator.comparing((Path p) -> lastModified(p)).thenComparing(p -> p.getFileName().toString()))
                    .toList();
        }
        int excess = candidates.size() + 1 - rotation.maxFiles(); // +1: the active file always stays
        for (int i = 0; i < excess; i++) {
            Files.deleteIfExists(candidates.get(i));
        }
    }

    private static long lastModified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return Long.MAX_VALUE; // unreadable: treat as newest, never delete it first
        }
    }

    private static ObjectNode toJson(SpanData span) throws JsonProcessingException {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("traceId", span.getTraceId());
        n.put("spanId", span.getSpanId());
        if (span.getParentSpanContext().isValid()) {
            n.put("parentSpanId", span.getParentSpanId());
        } else {
            n.putNull("parentSpanId");
        }
        n.put("name", span.getName());
        n.put("startEpochNanos", span.getStartEpochNanos());
        n.put("endEpochNanos", span.getEndEpochNanos());
        n.put("durationNanos", span.getEndEpochNanos() - span.getStartEpochNanos());
        n.put("status", span.getStatus().getStatusCode().name());
        n.put("statusMessage", span.getStatus().getDescription());
        ObjectNode attrs = n.putObject("attributes");
        span.getAttributes().forEach((k, v) -> attrs.put(k.getKey(), String.valueOf(v)));
        return n;
    }

    @Override
    public synchronized CompletableResultCode flush() {
        try {
            if (writer != null) {
                writer.flush();
            }
            return CompletableResultCode.ofSuccess();
        } catch (IOException e) {
            return CompletableResultCode.ofFailure();
        }
    }

    @Override
    public synchronized CompletableResultCode shutdown() {
        try {
            if (writer != null) {
                writer.close();
                writer = null;
            }
            return CompletableResultCode.ofSuccess();
        } catch (IOException e) {
            return CompletableResultCode.ofFailure();
        }
    }
}
