package com.example.bullettrain.track;

import java.util.Locale;
import javax.annotation.Nullable;

/**
 * Operating modes for the track-bound ATC/ATO Transponder (Balise) block (Phase 2 Stage 2A §3.1).
 *
 * <ol>
 *   <li>{@link #TSR}: Temporary Speed Restriction ({@code paramValue} = speed limit in b/s; {@code <= 0} clears TSR).</li>
 *   <li>{@link #DEAD_SECTION_NOTICE}: Advance warning of upcoming neutral/dead section (pre-coast / notch-off).</li>
 *   <li>{@link #ATO_STOP_PASS}: Redstone-linked ATO Stop/Pass toggle ({@code redstone == 0} = STOP at next station,
 *       {@code redstone > 0} = PASS through next station without stopping).</li>
 *   <li>{@link #GRADE_WARNING}: Steep downhill/uphill grade warning ({@code paramValue} = grade in percent).</li>
 * </ol>
 */
public enum TransponderMode {
    TSR("tsr", 40.0),
    TSR_CLEAR("tsr_clear", 0.0),
    DEAD_SECTION_NOTICE("dead_section", 150.0),
    ATO_STOP_PASS("ato_stop_pass", 0.0),
    GRADE_WARNING("grade", 3.5);

    private final String wireName;
    private final double defaultParamValue;

    TransponderMode(String wireName, double defaultParamValue) {
        this.wireName = wireName;
        this.defaultParamValue = defaultParamValue;
    }

    public String wireName() {
        return wireName;
    }

    public double defaultParamValue() {
        return defaultParamValue;
    }

    public TransponderMode next() {
        TransponderMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    @Nullable
    public static TransponderMode parse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "tsr", "speed", "speed_limit" -> TSR;
            case "tsr_clear", "clear_tsr", "tsr_end", "clear" -> TSR_CLEAR;
            case "dead_section", "dead_section_notice", "neutral" -> DEAD_SECTION_NOTICE;
            case "ato_stop_pass", "stop_pass", "pass", "ato" -> ATO_STOP_PASS;
            case "grade", "grade_warning", "slope" -> GRADE_WARNING;
            default -> null;
        };
    }

    public static TransponderMode parseOrDefault(@Nullable String raw, TransponderMode fallback) {
        TransponderMode parsed = parse(raw);
        return parsed != null ? parsed : fallback;
    }
}
