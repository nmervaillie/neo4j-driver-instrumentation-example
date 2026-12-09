package org.neo4j.driver.querytracing.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Loads spans from one .jsonl or .jsonl.zip (rotated) file, or from all of them in a directory. */
public final class TraceStore {

    private static final ObjectMapper MAPPER =
            new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final List<SpanRecord> spans = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private TraceStore() {}

    public static TraceStore load(Path path) {
        if (!Files.exists(path)) {
            throw new CliException("Trace path not found: " + path);
        }
        var store = new TraceStore();
        try {
            if (Files.isDirectory(path)) {
                List<Path> files;
                try (Stream<Path> s = Files.list(path)) {
                    files = s.filter(f -> isTraceFile(f)).sorted().toList();
                }
                if (files.isEmpty()) {
                    throw new CliException("No .jsonl trace files in " + path);
                }
                for (Path f : files) {
                    store.read(f);
                }
            } else {
                store.read(path);
            }
        } catch (IOException e) {
            throw new CliException("Cannot read " + path + ": " + e.getMessage());
        }
        if (store.spans.isEmpty()) {
            throw new CliException("No spans in " + path);
        }
        return store;
    }

    private static boolean isTraceFile(Path f) {
        String name = f.getFileName().toString();
        return name.endsWith(".jsonl") || name.endsWith(".jsonl.zip");
    }

    private void read(Path file) throws IOException {
        if (!file.getFileName().toString().endsWith(".zip")) {
            readLines(Files.newInputStream(file), file.getFileName().toString());
            return;
        }
        try (var zip = new ZipFile(file.toFile())) {
            for (var entry : Collections.list(zip.entries())) {
                if (entry.getName().endsWith(".jsonl")) {
                    readLines(zip.getInputStream(entry), file.getFileName() + "!" + entry.getName());
                }
            }
        } catch (ZipException e) {
            warnings.add("Skipped unreadable archive " + file.getFileName() + ": " + e.getMessage());
        }
    }

    private void readLines(InputStream in, String label) throws IOException {
        int lineNo = 0;
        // Lenient decoding: a line cut inside a multibyte character becomes unparsable JSON and is skipped.
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        List<String> lines;
        try (var reader = new BufferedReader(new InputStreamReader(in, decoder))) {
            lines = reader.lines().toList();
        }
        for (String line : lines) {
            lineNo++;
            if (line.isBlank()) {
                continue;
            }
            try {
                var span = MAPPER.readValue(line, SpanRecord.class);
                if (span.isComplete()) {
                    spans.add(span);
                } else {
                    warnings.add("Skipped incomplete span on line " + lineNo + " in " + label);
                }
            } catch (IOException e) {
                warnings.add("Skipped unreadable line " + lineNo + " in " + label);
            }
        }
    }

    public List<SpanRecord> spans() {
        return spans;
    }

    public List<String> warnings() {
        return warnings;
    }
}
