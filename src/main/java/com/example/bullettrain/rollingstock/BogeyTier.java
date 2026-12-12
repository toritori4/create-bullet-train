package com.example.bullettrain.rollingstock;

import com.example.bullettrain.config.Phase1Config;
import java.util.Locale;

/**
 * Bogey performance &amp; tilting tier (Spec v1.2 §4.3, Phase 1 Stage 1B §4.1).
 *
 * <p>Cleanly separates {@code comfortTiltFactor} from {@code derailTiltFactor} and enforces the ~200 km/h
 * ({@code 56.0 b/s}) hunting oscillation ceiling on tilting bogeys so ultra-high-speed operation requires
 * rigid {@link #HIGH_SPEED} bogeys + canted {@code HighSpeedTrackBlock}.
 */
public enum BogeyTier {
    /** Standard Create bogey: no tilt, conventional curve speed limit. */
    STANDARD,
    /** Rigid high-speed Shinkansen bogey: no active body tilt, stable up to 100 b/s (360 km/h) on canted slab track. */
    HIGH_SPEED,
    /** Passive (natural) tilting bogey: centrifugal tilt with first-order lag; hunting ceiling > 56 b/s. */
    PASSIVE_TILTING,
    /** Active lookahead tilting bogey: TrackGraph pre-tilt with minimal lag; higher derailTiltFactor; hunting ceiling > 56 b/s. */
    ACTIVE_TILTING;

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean isTilting() {
        return this == PASSIVE_TILTING || this == ACTIVE_TILTING;
    }

    public boolean hasLookahead() {
        return this == ACTIVE_TILTING;
    }

    public double maxTiltRad() {
        return switch (this) {
            case PASSIVE_TILTING -> Phase1Config.passiveTiltMaxRad();
            case ACTIVE_TILTING -> Phase1Config.activeTiltMaxRad();
            default -> 0.0;
        };
    }

    public double comfortTiltFactor() {
        return switch (this) {
            case PASSIVE_TILTING -> Phase1Config.passiveTiltComfortFactor();
            case ACTIVE_TILTING -> Phase1Config.activeTiltComfortFactor();
            default -> 0.0;
        };
    }

    public double derailTiltFactor() {
        return switch (this) {
            case PASSIVE_TILTING -> Phase1Config.passiveTiltDerailFactor();
            case ACTIVE_TILTING -> Phase1Config.activeTiltDerailFactor();
            default -> 0.0;
        };
    }

    public double responseTimeConstantS() {
        return switch (this) {
            case PASSIVE_TILTING -> Phase1Config.passiveTiltTimeConstantS();
            case ACTIVE_TILTING -> Phase1Config.activeTiltTimeConstantS();
            default -> 0.2;
        };
    }

    public double lookaheadSeconds() {
        return this == ACTIVE_TILTING ? Phase1Config.activeTiltLookaheadSeconds() : 0.0;
    }

    public double huntingThresholdBps() {
        return switch (this) {
            case HIGH_SPEED -> Phase1Config.highSpeedBogeyHuntingThresholdBps();
            case PASSIVE_TILTING, ACTIVE_TILTING -> Phase1Config.tiltingHuntingThresholdBps();
            case STANDARD -> Phase1Config.highSpeedBogeyHuntingThresholdBps();
        };
    }

    public double huntingHardCapBps() {
        return switch (this) {
            case PASSIVE_TILTING, ACTIVE_TILTING -> Phase1Config.tiltingHuntingHardCapBps();
            default -> Double.POSITIVE_INFINITY;
        };
    }

    public static BogeyTier parseSafe(String raw) {
        if (raw == null) {
            return STANDARD;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "standard", "normal", "std" -> STANDARD;
            case "high_speed", "highspeed", "hsr" -> HIGH_SPEED;
            case "passive", "passive_tilting", "natural" -> PASSIVE_TILTING;
            case "active", "active_tilting", "controlled" -> ACTIVE_TILTING;
            default -> STANDARD;
        };
    }
}
