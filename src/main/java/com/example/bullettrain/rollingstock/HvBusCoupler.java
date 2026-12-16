package com.example.bullettrain.rollingstock;

import com.example.bullettrain.config.Phase1Config;
import java.util.Locale;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * Logical inter-car High-Voltage Bus Coupler between adjacent carriages in a Loconautics consist
 * (Spec v1.2 §4.1 &amp; Phase 1 Stage 1A §3.1).
 *
 * <p>Strictly separates:
 * <ul>
 *   <li><b>HV electrical power bus</b> ({@link #hvBreakerClosed}): connects adjacent carriage virtual
 *       CEE bus nodes through a {@code 0.02 Ohm} virtual resistor when closed, and isolates them when open.</li>
 *   <li><b>Control &amp; safety communication link</b> ({@link #controlLinkActive}): remains active
 *       across physically coupled cars even when the HV breaker is OPEN or catenary supply is lost,
 *       guaranteeing server-side protective and emergency braking authority (1A-T2).</li>
 * </ul>
 */
public final class HvBusCoupler {

    public enum BreakerMode {
        /**
         * Normal automatic operation: inter-unit tie breaker opens automatically on cross-feeder straddling
         * so each unit executes independent 2-stage BBM, then re-closes once feeders match.
         */
        AUTO,
        /**
         * Manual HV isolation ({@code /btdebug phase1a set_breaker open}): opens main/bus HV breakers
         * (HV traction = 0 W) while preserving {@code controlLinkActive = true}.
         */
        OPEN,
        /**
         * Forced tie closed ({@code /btdebug phase1a set_breaker close}): keeps tie breaker closed across
         * air sections to exercise the fallback conducting-bus-group 2-stage {@code SWITCHING_BREAK}.
         */
        CLOSE,
        /**
         * Inter-unit tie breaker forced OPEN ({@code /btdebug phase1a set_breaker tie_open}): isolates
         * Unit 0 and Unit 1 across the Car 3-4 tie coupler while keeping each unit's internal HV bus closed
         * so an un-pantographed / disconnected unit's M-cars lose power independently (Stage 3A §1.2, 3A-T1).
         */
        TIE_OPEN;

        @Nullable
        public static BreakerMode parse(@Nullable String raw) {
            if (raw == null) {
                return null;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "auto" -> AUTO;
                case "open" -> OPEN;
                case "close", "closed" -> CLOSE;
                case "tie_open", "split" -> TIE_OPEN;
                default -> null;
            };
        }

        public String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final int couplerIndex;
    private final UUID carASubLevelId;
    private final UUID carBSubLevelId;
    private final boolean isUnitTieBreaker;
    private final double busResistanceOhm;
    private boolean hvBreakerClosed;
    private boolean controlLinkActive;

    public HvBusCoupler(
            int couplerIndex,
            UUID carASubLevelId,
            UUID carBSubLevelId,
            boolean isUnitTieBreaker,
            boolean hvBreakerClosed,
            boolean controlLinkActive
    ) {
        this.couplerIndex = couplerIndex;
        this.carASubLevelId = carASubLevelId;
        this.carBSubLevelId = carBSubLevelId;
        this.isUnitTieBreaker = isUnitTieBreaker;
        this.busResistanceOhm = Phase1Config.hvBusCouplerResistanceOhm();
        this.hvBreakerClosed = hvBreakerClosed;
        this.controlLinkActive = controlLinkActive;
    }

    public int couplerIndex() {
        return couplerIndex;
    }

    public UUID carASubLevelId() {
        return carASubLevelId;
    }

    public UUID carBSubLevelId() {
        return carBSubLevelId;
    }

    public boolean isUnitTieBreaker() {
        return isUnitTieBreaker;
    }

    public double busResistanceOhm() {
        return busResistanceOhm;
    }

    public boolean isHvBreakerClosed() {
        return hvBreakerClosed;
    }

    public void setHvBreakerClosed(boolean closed) {
        this.hvBreakerClosed = closed;
    }

    /**
     * Control / emergency brake communication link across this coupler.
     * Strictly independent of {@link #isHvBreakerClosed()} (Spec v1.2 §4.1).
     */
    public boolean isControlLinkActive() {
        return controlLinkActive;
    }

    public void setControlLinkActive(boolean active) {
        this.controlLinkActive = active;
    }
}
