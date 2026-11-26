package com.example.ecoscan

/**
 * Calibration profile for flex-fuel vehicles.
 * // ECO-R02
 */
data class VehicleCalibrationProfile(
    val id: String,
    val name: String,
    val targetIdleRpm: Int = 750,
    val idleRpmMin: Int = 650,
    val idleRpmMax: Int = 950,
    val mapIdealMinKpa: Float = 26f,
    val mapIdealMaxKpa: Float = 35f,
    val mapAlertKpa: Float = 38f,
    val ectIdealMinC: Float = 88f,
    val ectIdealMaxC: Float = 99f,
    val ectThermostatOpenAlertC: Float = 82f,
    val ectOverheatCriticalC: Float = 105f,
    val tpsIdleAlertPct: Float = 16f
) {
    companion object {
        // ECO-R02: Perfil padrão calibrado para o Renault Sandero Stepway 1.6 16V SCe Flex
        val SANDERO_16_16V_SCE_FLEX = VehicleCalibrationProfile(
            id = "renault_sandero_16_16v_sce_flex",
            name = "Renault Sandero Stepway 1.6 16V SCe Flex",
            targetIdleRpm = 750,
            idleRpmMin = 650,
            idleRpmMax = 950,
            mapIdealMinKpa = 26f,
            mapIdealMaxKpa = 35f,
            mapAlertKpa = 38f,
            ectIdealMinC = 88f,
            ectIdealMaxC = 99f,
            ectThermostatOpenAlertC = 82f,
            ectOverheatCriticalC = 105f,
            tpsIdleAlertPct = 16f
        )
    }
}

/**
 * Explicit simulation scenarios isolated from real hardware connections.
 * // ECO-R01
 */
enum class SimulationScenario(val displayName: String, val description: String) {
    HEALTHY(
        displayName = "Motor Saudável (Referência)",
        description = "Todos os sistemas dentro da faixa ideal para o Sandero 1.6 16V SCe"
    ),
    LEAN_AIR_LEAK_SLOW_O2(
        displayName = "Mistura Pobre + Sonda Lenta",
        description = "Simula entrada falsa de ar (Fuel Trim +11%), MAP 41 kPa e Sonda Lambda < 0,5 Hz"
    ),
    DIRTY_TBI_OPEN_THERMOSTAT(
        displayName = "TBI Carbonizado + Termostática Aberta",
        description = "Simula TPS em marcha lenta > 18%, ECT abaixo de 80°C e 1 DTC ativo (P0128)"
    )
}

enum class TelemetrySourceType {
    DISCONNECTED,
    ELM327_ACTIVE,
    SIMULATION_ACTIVE
}

enum class EcoScanPhase {
    IDLE,
    PRE_CHECK,
    COLLECTING,
    COMPLETED,
    ABORTED
}

enum class SystemHealthStatus(val label: String) {
    OK("OK"),
    ATTENTION("Atenção"),
    ALERT("Alerta"),
    CRITICAL("Crítico")
}

enum class ScoreTier(val label: String) {
    GREEN("Excelente"),
    YELLOW("Atenção"),
    RED("Crítico")
}

/**
 * Single 500ms telemetry sample with the 10 required OBD-II PIDs.
 * // ECO-R04
 */
data class EcoScanSample(
    val timestampMs: Long,
    val ectC: Float,               // PID 0x05
    val stftPct: Float,            // PID 0x06
    val ltftPct: Float,            // PID 0x07
    val mapKpa: Float,             // PID 0x0B
    val rpm: Int,                  // PID 0x0C
    val speedKmh: Int,             // PID 0x0D
    val timingAdvanceDeg: Float,   // PID 0x0E
    val tpsPct: Float,             // PID 0x11
    val o2B1S1V: Float,            // PID 0x14
    val batteryV: Float            // PID 0x42
)

data class PreConditionCheck(
    val canStart: Boolean,
    val blockedByMovement: Boolean,
    val coldEngineWarning: Boolean,
    val unstableIdleWarning: Boolean,
    val ectC: Float,
    val rpm: Int,
    val speedKmh: Int,
    val message: String
)

data class MetricStats(
    val avg: Float,
    val min: Float,
    val max: Float
)

data class SystemDiagnosticCard(
    val id: String,
    val title: String,
    val status: SystemHealthStatus,
    val valueSummary: String,
    val diagnosis: String,
    val recommendation: String,
    val earnedPoints: Float,
    val maxPoints: Float
)

data class EcoScanAnalysisResult(
    val id: Long = 0L,
    val timestampUtcMs: Long,
    val profileId: String,
    val profileName: String,
    val isSimulation: Boolean,
    val scenarioName: String?,
    val preConditionCaveat: String?,
    val sampleCount: Int,
    val durationSec: Int,
    val fuelTrimTotalPct: Float,
    val stftStats: MetricStats,
    val ltftStats: MetricStats,
    val o2Crossings: Int,
    val o2FrequencyHz: Float,
    val o2Stats: MetricStats,
    val mapStats: MetricStats,
    val ectStats: MetricStats,
    val tpsStats: MetricStats,
    val rpmStats: MetricStats,
    val timingAdvanceStats: MetricStats,
    val batteryStats: MetricStats,
    val confirmedDtcs: List<String>,
    val pendingDtcs: List<String>,
    val systemCards: List<SystemDiagnosticCard>,
    val scoreGeral: Int,
    val scoreTier: ScoreTier
)

enum class AiProvider(
    val displayName: String,
    val defaultModel: String,
    val endpointUrl: String
) {
    GROQ(
        displayName = "Groq",
        defaultModel = "llama-3.3-70b-versatile",
        endpointUrl = "https://api.groq.com/openai/v1/chat/completions"
    ),
    MISTRAL(
        displayName = "Mistral",
        defaultModel = "mistral-small-latest",
        endpointUrl = "https://api.mistral.ai/v1/chat/completions"
    ),
    DEEPSEEK(
        displayName = "DeepSeek",
        defaultModel = "deepseek-chat",
        endpointUrl = "https://api.deepseek.com/chat/completions"
    ),
    GEMINI(
        displayName = "Gemini",
        defaultModel = "gemini-2.5-flash",
        endpointUrl = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
    )
}

data class AiExpertAdvice(
    val providerName: String,
    val modelName: String,
    val text: String,
    val generatedAtUtcMs: Long,
    val isOfflineFallback: Boolean
)
