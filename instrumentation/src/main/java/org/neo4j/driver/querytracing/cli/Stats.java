package org.neo4j.driver.querytracing.cli;

import java.util.List;

final class Stats {

    /** Nearest-rank percentile over durations in milliseconds; input need not be sorted. */
    static double percentile(List<Double> valuesMs, double p) {
        var sorted = valuesMs.stream().sorted().toList();
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return sorted.get(Math.max(rank, 1) - 1);
    }

    private Stats() {}
}
