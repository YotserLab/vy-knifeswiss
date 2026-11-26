package com.example.ecoscan

import com.example.transport.BluetoothObdManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Orchestrates the 60-second EcoScan telemetry collection at 500ms intervals.
 * Handles both real ELM327 Bluetooth/Wi-Fi adapters and explicit Simulation Mode.
 * // ECO-R03, ECO-R04, ECO-R05
 */
class EcoScanCollector(
    private val obdManager: BluetoothObdManager
) {
    companion object {
        const val COLLECTION_DURATION_SEC = 60
        const val POLL_INTERVAL_MS = 500L
        const val TOTAL_TICKS = (COLLECTION_DURATION_SEC * 1000L / POLL_INTERVAL_MS).toInt() // 120 samples
    }

    sealed class CollectionOutcome {
        data class Success(
            val samples: List<EcoScanSample>,
            val confirmedDtcs: List<String>,
            val pendingDtcs: List<String>
        ) : CollectionOutcome()

        data class Aborted(val reason: String) : CollectionOutcome()
    }

    /**
     * Reads a single live snapshot for pre-condition verification before starting the 60s test.
     * // ECO-R03
     */
    suspend fun readCurrentSnapshot(
        isSimulation: Boolean,
        scenario: SimulationScenario
    ): EcoScanSample? {
        if (isSimulation) {
            return EcoScanSimulator.generateSample(scenario, tickIndex = 0)
        }
        val data = obdManager.pollEcoScanSnapshot() ?: return null
        return data.toEcoScanSample(System.currentTimeMillis())
    }

    /**
     * Runs the 60-second collection loop polling every 500ms.
     * Aborts and discards partial samples on connection drop, cancellation, or vehicle movement (> 0 km/h).
     * // ECO-R04, ECO-R05
     */
    suspend fun runCollection(
        isSimulation: Boolean,
        scenario: SimulationScenario,
        onProgress: (elapsedSec: Int, totalSec: Int, latestSample: EcoScanSample) -> Unit
    ): CollectionOutcome {
        val samples = ArrayList<EcoScanSample>(TOTAL_TICKS)
        try {
            val confirmedDtcs: List<String>
            val pendingDtcs: List<String>

            if (isSimulation) {
                confirmedDtcs = EcoScanSimulator.getConfirmedDtcs(scenario)
                pendingDtcs = EcoScanSimulator.getPendingDtcs(scenario)
            } else {
                // ECO-R04: Mode 03 (Confirmed) e Mode 07 (Pending)
                val dtcs = obdManager.readDtcs()
                confirmedDtcs = dtcs.filter { !it.isPending }.map { it.code }.distinct()
                pendingDtcs = dtcs.filter { it.isPending }.map { it.code }.distinct()
            }

            for (tick in 0 until TOTAL_TICKS) {
                if (!coroutineContext.isActive) {
                    samples.clear() // ECO-R05: descarta amostras parciais
                    return CollectionOutcome.Aborted("Análise cancelada pelo usuário.")
                }

                val cycleStartMs = System.currentTimeMillis()
                val sample = if (isSimulation) {
                    EcoScanSimulator.generateSample(scenario, tick, cycleStartMs)
                } else {
                    val data = obdManager.pollEcoScanSnapshot()
                    if (data == null || !obdManager.isConnected.value) {
                        samples.clear() // ECO-R05
                        return CollectionOutcome.Aborted("Conexão com o adaptador ELM327 perdida durante a coleta.")
                    }
                    data.toEcoScanSample(cycleStartMs)
                }

                // ECO-R05: movimento (> 0 km/h) durante os 60s aborta e descarta
                if (sample.speedKmh > 0) {
                    samples.clear()
                    return CollectionOutcome.Aborted(
                        "Veículo entrou em movimento (${sample.speedKmh} km/h). Coleta abortada para segurança e precisão."
                    )
                }

                samples.add(sample)
                val elapsedSec = ((tick + 1) * POLL_INTERVAL_MS / 1000L).toInt().coerceAtMost(COLLECTION_DURATION_SEC)
                onProgress(elapsedSec, COLLECTION_DURATION_SEC, sample)

                val elapsedLoopMs = System.currentTimeMillis() - cycleStartMs
                val remainingMs = POLL_INTERVAL_MS - elapsedLoopMs
                if (remainingMs > 0) {
                    delay(remainingMs)
                }
            }

            return CollectionOutcome.Success(
                samples = samples.toList(),
                confirmedDtcs = confirmedDtcs,
                pendingDtcs = pendingDtcs
            )
        } catch (ce: CancellationException) {
            samples.clear() // ECO-R05
            throw ce
        } catch (e: Exception) {
            samples.clear() // ECO-R05
            return CollectionOutcome.Aborted("Falha na coleta telemétrica: ${e.message ?: "erro desconhecido"}")
        }
    }

    private fun com.example.transport.ObdData.toEcoScanSample(timestampMs: Long): EcoScanSample {
        return EcoScanSample(
            timestampMs = timestampMs,
            ectC = (coolantTempC ?: 0).toFloat(),
            stftPct = shortFuelTrimB1Pct ?: 0f,
            ltftPct = longFuelTrimB1Pct ?: 0f,
            mapKpa = (mapKpa ?: 0).toFloat(),
            rpm = rpm ?: 0,
            speedKmh = speedKmh ?: 0,
            timingAdvanceDeg = ignitionAdvanceDeg ?: 0f,
            tpsPct = throttlePct ?: 0f,
            o2B1S1V = o2B1S1Voltage ?: 0f,
            batteryV = controlModuleVoltage ?: obdPortVoltage ?: 0f
        )
    }
}
