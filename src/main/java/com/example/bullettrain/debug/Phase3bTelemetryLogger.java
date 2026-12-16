package com.example.bullettrain.debug;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;

/**
 * Phase 3 Stage 3B deployment / survival / undo / distance-limit CSV telemetry writer
 * ({@code run/logs/bullet_train/phase3b/<test_id>_run<N>.csv}).
 *
 * <p>Driving runs ({@code 3b_t1_*}, {@code 3b_t2_*}, {@code 3b_reg_*}) use {@link Phase3aTelemetryLogger#HEADER}
 * written directly into {@code run/logs/bullet_train/phase3b/}.
 */
public final class Phase3bTelemetryLogger {

    public static final String OPS_HEADER =
            "tick,test_id,op_type,status_code,success,connection_mode,support_mode,wire_height_offset,"
                    + "route_length_blocks,max_allowed_distance,min_curvature_radius,min_span_blocks,max_span_blocks,"
                    + "max_chord_horiz_err,max_chord_vert_err,tunnel_holders_count,outdoor_holders_count,"
                    + "holders_placed,spans_connected,support_blocks_placed,air_section_inserted,distinct_feeders_count,"
                    + "survival_mode,materials_sufficient,exec_time_ms,tick_ms,"
                    + "undo_spans_removed,undo_holders_removed,undo_supports_removed,"
                    + "undo_leftover_blocks,undo_leftover_wires,undo_refund_exact";

    public record OpsRow(
            long tick,
            String testId,
            String opType,
            String statusCode,
            boolean success,
            String connectionMode,
            String supportMode,
            int wireHeightOffset,
            double routeLengthBlocks,
            int maxAllowedDistance,
            double minCurvatureRadius,
            double minSpanBlocks,
            double maxSpanBlocks,
            double maxChordHorizErr,
            double maxChordVertErr,
            int tunnelHoldersCount,
            int outdoorHoldersCount,
            int holdersPlaced,
            int spansConnected,
            int supportBlocksPlaced,
            boolean airSectionInserted,
            int distinctFeedersCount,
            boolean survivalMode,
            boolean materialsSufficient,
            double execTimeMs,
            double tickMs,
            int undoSpansRemoved,
            int undoHoldersRemoved,
            int undoSupportsRemoved,
            int undoLeftoverBlocks,
            int undoLeftoverWires,
            boolean undoRefundExact
    ) {
        public String toCsvLine() {
            double safeMinR = Double.isFinite(minCurvatureRadius) ? minCurvatureRadius : 999999.0;
            return String.format(
                    Locale.ROOT,
                    "%d,%s,%s,%s,%s,%s,%s,%d,%.3f,%d,%.3f,%.3f,%.3f,%.4f,%.4f,%d,%d,%d,%d,%d,%s,%d,%s,%s,%.3f,%.3f,%d,%d,%d,%d,%d,%s",
                    tick,
                    sanitize(testId),
                    sanitize(opType),
                    sanitize(statusCode),
                    success,
                    sanitize(connectionMode),
                    sanitize(supportMode),
                    wireHeightOffset,
                    routeLengthBlocks,
                    maxAllowedDistance,
                    safeMinR,
                    minSpanBlocks,
                    maxSpanBlocks,
                    maxChordHorizErr,
                    maxChordVertErr,
                    tunnelHoldersCount,
                    outdoorHoldersCount,
                    holdersPlaced,
                    spansConnected,
                    supportBlocksPlaced,
                    airSectionInserted,
                    distinctFeedersCount,
                    survivalMode,
                    materialsSufficient,
                    execTimeMs,
                    tickMs,
                    undoSpansRemoved,
                    undoHoldersRemoved,
                    undoSupportsRemoved,
                    undoLeftoverBlocks,
                    undoLeftoverWires,
                    undoRefundExact
            );
        }
    }

    private Phase3bTelemetryLogger() {
    }

    public static synchronized Path writeOpsRow(
            MinecraftServer server,
            String testId,
            int runNo,
            boolean overwrite,
            OpsRow row
    ) throws IOException {
        String sanitized = testId.replaceAll("[^a-zA-Z0-9_\\-]", "_");
        if (sanitized.isEmpty()) {
            sanitized = "phase3b_ops";
        }
        Path dir = server.getServerDirectory()
                .resolve("logs")
                .resolve("bullet_train")
                .resolve("phase3b");
        Files.createDirectories(dir);

        Path file = dir.resolve(sanitized + "_run" + runNo + ".csv");
        boolean writeHeader = overwrite || !Files.exists(file) || Files.size(file) == 0;
        StandardOpenOption[] opts = overwrite
                ? new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE}
                : new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE};

        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8, opts)) {
            if (writeHeader) {
                w.write(OPS_HEADER);
                w.newLine();
            }
            w.write(row.toCsvLine());
            w.newLine();
            w.flush();
        }
        return file;
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.replace(',', '_').replace('\n', '_').replace('\r', '_');
    }
}
