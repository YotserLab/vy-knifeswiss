package com.example.ecoscan

import kotlin.math.PI
import kotlin.math.sin

/**
 * Explicit Demo/Simulation telemetry generator for EcoScan OBD2.
 * Always isolated from real Bluetooth/Wi-Fi ELM327 connections and visually flagged.
 * // ECO-R01
 */
object EcoScanSimulator {

    /**
     * Generates a single telemetry sample for a given tick index (500ms per tick) and scenario.
     * // ECO-R01, ECO-R04
     */
    fun generateSample(
        scenario: SimulationScenario,
        tickIndex: Int,
        timestampMs: Long = System.currentTimeMillis()
    ): EcoScanSample {
        // 120 ticks = 60 seconds at 500ms interval
        val tSec = tickIndex * 0.5f

        return when (scenario) {
            SimulationScenario.HEALTHY -> {
                // O2 oscillates at ~1.0 Hz between 0.12V and 0.85V (120 crossings / 2 / 60 = 1.0 Hz)
                val o2Wave = 0.485f + 0.365f * sin(2f * PI.toFloat() * 0.9f * tSec)
                EcoScanSample(
                    timestampMs = timestampMs,
                    ectC = 92f + 0.4f * sin(tSec * 0.1f),
                    stftPct = 1.2f + 1.5f * sin(tSec * 0.7f),
                    ltftPct = 0.8f,
                    mapKpa = 30.5f + 0.5f * sin(tSec * 0.5f),
                    rpm = 750 + (8 * sin(tSec * 1.1f)).toInt(),
                    speedKmh = 0,
                    timingAdvanceDeg = 9.5f + 1.0f * sin(tSec * 0.6f),
                    tpsPct = 12.2f,
                    o2B1S1V = o2Wave.coerceIn(0.05f, 0.95f),
                    batteryV = 14.1f
                )
            }

            SimulationScenario.LEAN_AIR_LEAK_SLOW_O2 -> {
                // Slow O2 (~0.25 Hz) + Lean Fuel Trim (+11.5%) + High MAP (41.5 kPa)
                val o2Wave = 0.45f + 0.35f * sin(2f * PI.toFloat() * 0.25f * tSec)
                EcoScanSample(
                    timestampMs = timestampMs,
                    ectC = 93f,
                    stftPct = 4.5f + 1.2f * sin(tSec * 0.5f),
                    ltftPct = 7.0f,
                    mapKpa = 41.5f + 0.8f * sin(tSec * 0.4f),
                    rpm = 830 + (15 * sin(tSec * 1.3f)).toInt(),
                    speedKmh = 0,
                    timingAdvanceDeg = 12.0f,
                    tpsPct = 13.5f,
                    o2B1S1V = o2Wave.coerceIn(0.05f, 0.90f),
                    batteryV = 13.9f
                )
            }

            SimulationScenario.DIRTY_TBI_OPEN_THERMOSTAT -> {
                // Cold ECT (76°C - thermostat stuck open) + Dirty TBI (TPS 18.4%)
                val o2Wave = 0.48f + 0.36f * sin(2f * PI.toFloat() * 0.85f * tSec)
                EcoScanSample(
                    timestampMs = timestampMs,
                    ectC = 76.5f + 0.5f * sin(tSec * 0.2f),
                    stftPct = 2.0f + 1.0f * sin(tSec * 0.6f),
                    ltftPct = 2.4f,
                    mapKpa = 33.0f,
                    rpm = 780 + (10 * sin(tSec * 0.9f)).toInt(),
                    speedKmh = 0,
                    timingAdvanceDeg = 11.0f,
                    tpsPct = 18.4f,
                    o2B1S1V = o2Wave.coerceIn(0.05f, 0.92f),
                    batteryV = 14.2f
                )
            }
        }
    }

    fun getConfirmedDtcs(scenario: SimulationScenario): List<String> = when (scenario) {
        SimulationScenario.HEALTHY -> emptyList()
        SimulationScenario.LEAN_AIR_LEAK_SLOW_O2 -> listOf("P0171")
        SimulationScenario.DIRTY_TBI_OPEN_THERMOSTAT -> listOf("P0128")
    }

    fun getPendingDtcs(scenario: SimulationScenario): List<String> = when (scenario) {
        SimulationScenario.HEALTHY -> emptyList()
        SimulationScenario.LEAN_AIR_LEAK_SLOW_O2 -> listOf("P0133")
        SimulationScenario.DIRTY_TBI_OPEN_THERMOSTAT -> emptyList()
    }
}
