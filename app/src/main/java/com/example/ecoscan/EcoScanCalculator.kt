package com.example.ecoscan

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin diagnostic rules engine for EcoScan OBD2.
 * Covers pre-conditions, 5 system evaluations, weighted 0..100 score, JSON payload, and offline advice.
 */
object EcoScanCalculator {

    private const val O2_LOW_THRESHOLD_V = 0.20f
    private const val O2_HIGH_THRESHOLD_V = 0.70f

    /**
     * Evaluates pre-conditions before starting the 60s collection.
     * // ECO-R03
     */
    fun evaluatePreConditions(
        ectC: Float,
        rpm: Int,
        speedKmh: Int,
        profile: VehicleCalibrationProfile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX
    ): PreConditionCheck {
        if (speedKmh > 0) {
            return PreConditionCheck(
                canStart = false,
                blockedByMovement = true,
                coldEngineWarning = ectC < 85f,
                unstableIdleWarning = rpm !in profile.idleRpmMin..profile.idleRpmMax,
                ectC = ectC,
                rpm = rpm,
                speedKmh = speedKmh,
                message = "Veículo em movimento (${speedKmh} km/h). Pare o carro em local seguro antes de iniciar a análise."
            )
        }

        val cold = ectC < 85f
        val badIdle = rpm !in profile.idleRpmMin..profile.idleRpmMax
        val warnings = mutableListOf<String>()
        if (cold) warnings.add("Motor ainda abaixo de 85°C (${ectC.roundToInt()}°C)")
        if (badIdle) warnings.add("RPM fora da marcha lenta ideal ${profile.idleRpmMin}–${profile.idleRpmMax} RPM (${rpm} RPM)")

        val msg = if (warnings.isEmpty()) {
            "Pré-condições ideais atingidas (motor aquecido, 0 km/h, marcha lenta estável, desligue o A/C)."
        } else {
            warnings.joinToString("; ") + ". Deseja iniciar mesmo assim? O relatório marcará uma ressalva."
        }

        return PreConditionCheck(
            canStart = true,
            blockedByMovement = false,
            coldEngineWarning = cold,
            unstableIdleWarning = badIdle,
            ectC = ectC,
            rpm = rpm,
            speedKmh = speedKmh,
            message = msg
        )
    }

    /**
     * Counts full O2 sensor crossings across 0.45V (transitions between < 0.2V and > 0.7V).
     * Frequency in Hz = crossings / 2.0 / durationSec.
     * // ECO-R07
     */
    fun countO2Crossings(voltages: List<Float>): Int {
        var state = 0 // -1 = low (<0.2V), 1 = high (>0.7V), 0 = unknown
        var crossings = 0
        for (v in voltages) {
            if (v < O2_LOW_THRESHOLD_V) {
                if (state == 1) crossings++
                state = -1
            } else if (v > O2_HIGH_THRESHOLD_V) {
                if (state == -1) crossings++
                state = 1
            }
        }
        return crossings
    }

    fun calculateO2FrequencyHz(crossings: Int, durationSec: Int = 60): Float {
        if (durationSec <= 0) return 0f
        return crossings / 2f / durationSec.toFloat()
    }

    /**
     * Evaluates Fuel Trim Total = avg(STFT) + avg(LTFT).
     * // ECO-R06
     */
    fun evaluateFuelTrim(stftAvg: Float, ltftAvg: Float): SystemDiagnosticCard {
        val total = stftAvg + ltftAvg
        val absTotal = abs(total)
        val formattedTotal = String.format(Locale.US, "%+.1f%%", total)

        return when {
            absTotal <= 5f -> SystemDiagnosticCard(
                id = "fuel_trim",
                title = "Mistura Ar/Combustível",
                status = SystemHealthStatus.OK,
                valueSummary = "Fuel Trim Total: $formattedTotal",
                diagnosis = "Mistura estequiométrica equilibrada dentro da faixa ideal (-5% a +5%).",
                recommendation = "Sistema de alimentação e injeção operando com eficiência nominal.",
                earnedPoints = 25f,
                maxPoints = 25f
            )
            absTotal <= 7f -> SystemDiagnosticCard(
                id = "fuel_trim",
                title = "Mistura Ar/Combustível",
                status = SystemHealthStatus.ATTENTION,
                valueSummary = "Fuel Trim Total: $formattedTotal",
                diagnosis = "Desvio moderado de correção de combustível (faixa de atenção ±5% a ±7%).",
                recommendation = "Acompanhar qualidade do combustível e verificar filtro de combustível na próxima revisão.",
                earnedPoints = 15f,
                maxPoints = 25f
            )
            total > 7f -> SystemDiagnosticCard(
                id = "fuel_trim",
                title = "Mistura Ar/Combustível",
                status = SystemHealthStatus.ALERT,
                valueSummary = "Fuel Trim Total: $formattedTotal (Pobre)",
                diagnosis = "Alerta de mistura pobre (> +7%): ECU injetando combustível extra para compensar excesso de ar ou falta de vazão.",
                recommendation = "Verificar possível entrada falsa de ar no coletor/mangueiras, bicos injetores sujos ou bomba de combustível fraca.",
                earnedPoints = 5f,
                maxPoints = 25f
            )
            else -> SystemDiagnosticCard(
                id = "fuel_trim",
                title = "Mistura Ar/Combustível",
                status = SystemHealthStatus.ALERT,
                valueSummary = "Fuel Trim Total: $formattedTotal (Rica)",
                diagnosis = "Alerta de mistura rica (< -7%): excesso de combustível detectado, gerando desperdício e carbonização.",
                recommendation = "Verificar bico injetor gotejando, regulador de pressão, sensor A/F descalibrado ou válvula de purga do cânister.",
                earnedPoints = 5f,
                maxPoints = 25f
            )
        }
    }

    /**
     * Evaluates O2 Sensor (B1S1) oscillation health.
     * // ECO-R07
     */
    fun evaluateO2Sensor(freqHz: Float, crossings: Int): SystemDiagnosticCard {
        val formattedHz = String.format(Locale.US, "%.2f Hz (%d cruz.)", freqHz, crossings)
        return when {
            freqHz >= 0.80f -> SystemDiagnosticCard(
                id = "o2_sensor",
                title = "Sonda Lambda (Pré-Cat)",
                status = SystemHealthStatus.OK,
                valueSummary = formattedHz,
                diagnosis = "Resposta rápida (>= 0,80 Hz), garantindo controle fino da mistura ar/combustível.",
                recommendation = "Sonda em excelente estado; manter manutenção preventiva de velas e filtro de ar.",
                earnedPoints = 25f,
                maxPoints = 25f
            )
            freqHz >= 0.50f -> SystemDiagnosticCard(
                id = "o2_sensor",
                title = "Sonda Lambda (Pré-Cat)",
                status = SystemHealthStatus.ATTENTION,
                valueSummary = formattedHz,
                diagnosis = "Velocidade de comutação intermediária (0,50 a 0,79 Hz). Início de perda de agilidade.",
                recommendation = "Monitorar em análises futuras; verificar estado das velas e possível contaminação por combustível ruim.",
                earnedPoints = 15f,
                maxPoints = 25f
            )
            else -> SystemDiagnosticCard(
                id = "o2_sensor",
                title = "Sonda Lambda (Pré-Cat)",
                status = SystemHealthStatus.ALERT,
                valueSummary = formattedHz,
                diagnosis = "Sonda Lambda Lenta/Cansada (< 0,50 Hz) — alto impacto no consumo de combustível.",
                recommendation = "Testar resistência de aquecimento e chicote da sonda B1S1; programar substituição por peça original/OEM.",
                earnedPoints = 5f,
                maxPoints = 25f
            )
        }
    }

    /**
     * Evaluates Intake Manifold Absolute Pressure (MAP) at idle.
     * // ECO-R08
     */
    fun evaluateMap(
        mapAvgKpa: Float,
        profile: VehicleCalibrationProfile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX
    ): SystemDiagnosticCard {
        val formatted = String.format(Locale.US, "%.1f kPa", mapAvgKpa)
        return when {
            mapAvgKpa in profile.mapIdealMinKpa..profile.mapIdealMaxKpa -> SystemDiagnosticCard(
                id = "map_intake",
                title = "Admissão / Vácuo (MAP)",
                status = SystemHealthStatus.OK,
                valueSummary = formatted,
                diagnosis = "Vácuo em marcha lenta saudável (26 a 35 kPa para motor 1.6 16V aspirado).",
                recommendation = "Vedação do coletor e sincronismo mecânico dentro do esperado.",
                earnedPoints = 20f,
                maxPoints = 20f
            )
            mapAvgKpa > profile.mapAlertKpa -> SystemDiagnosticCard(
                id = "map_intake",
                title = "Admissão / Vácuo (MAP)",
                status = SystemHealthStatus.ALERT,
                valueSummary = formatted,
                diagnosis = "Vácuo fraco em marcha lenta (> 38 kPa), reduzindo eficiência volumétrica e elevando consumo.",
                recommendation = "Inspecionar filtro de ar obstruído, entrada falsa de ar no coletor/servo-freio ou ponto de ignição/sincronismo fora.",
                earnedPoints = 4f,
                maxPoints = 20f
            )
            else -> SystemDiagnosticCard(
                id = "map_intake",
                title = "Admissão / Vácuo (MAP)",
                status = SystemHealthStatus.ATTENTION,
                valueSummary = formatted,
                diagnosis = "Pressão no coletor levemente fora da faixa ideal (${profile.mapIdealMinKpa.toInt()}–${profile.mapIdealMaxKpa.toInt()} kPa).",
                recommendation = "Conferir limpeza do sensor MAP e estado do filtro de ar.",
                earnedPoints = 12f,
                maxPoints = 20f
            )
        }
    }

    /**
     * Evaluates Engine Coolant Temperature (ECT) thermal stability.
     * // ECO-R09
     */
    fun evaluateThermal(
        ectAvgC: Float,
        profile: VehicleCalibrationProfile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX
    ): SystemDiagnosticCard {
        val formatted = String.format(Locale.US, "%.1f °C", ectAvgC)
        return when {
            ectAvgC >= profile.ectOverheatCriticalC -> SystemDiagnosticCard(
                id = "thermal",
                title = "Temperatura do Motor",
                status = SystemHealthStatus.CRITICAL,
                valueSummary = formatted,
                diagnosis = "Superaquecimento crítico (>= 105°C)! Risco iminente de dano ao cabeçote.",
                recommendation = "Desligar o motor com segurança e verificar ventoinha, nível de fluido e bomba d'água imediatamente.",
                earnedPoints = 0f,
                maxPoints = 15f
            )
            ectAvgC < profile.ectThermostatOpenAlertC -> SystemDiagnosticCard(
                id = "thermal",
                title = "Temperatura do Motor",
                status = SystemHealthStatus.ALERT,
                valueSummary = formatted,
                diagnosis = "Possível válvula termostática travada aberta (< 82°C): motor trabalha frio e injeta mistura mais rica.",
                recommendation = "Avaliar substituição da válvula termostática e conferir sensor de temperatura (ECT).",
                earnedPoints = 4f,
                maxPoints = 15f
            )
            ectAvgC in profile.ectIdealMinC..profile.ectIdealMaxC -> SystemDiagnosticCard(
                id = "thermal",
                title = "Temperatura do Motor",
                status = SystemHealthStatus.OK,
                valueSummary = formatted,
                diagnosis = "Estabilidade térmica ideal (88°C a 99°C) para queima eficiente do combustível.",
                recommendation = "Sistema de arrefecimento funcionando corretamente.",
                earnedPoints = 15f,
                maxPoints = 15f
            )
            else -> SystemDiagnosticCard(
                id = "thermal",
                title = "Temperatura do Motor",
                status = SystemHealthStatus.ATTENTION,
                valueSummary = formatted,
                diagnosis = "Temperatura fora do ponto ótimo (88–99°C), podendo indicar aquecimento incompleto ou arrefecimento limítrofe.",
                recommendation = "Verificar acionamento do eletroventilador e concentração do aditivo do radiador.",
                earnedPoints = 9f,
                maxPoints = 15f
            )
        }
    }

    /**
     * Evaluates Throttle Body (TBI) carbonization via idle TPS %.
     * // ECO-R10
     */
    fun evaluateTbi(
        tpsAvgPct: Float,
        timingAvgDeg: Float,
        profile: VehicleCalibrationProfile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX
    ): SystemDiagnosticCard {
        val formatted = String.format(Locale.US, "TPS %.1f%% · Avanço %.1f°", tpsAvgPct, timingAvgDeg)
        return if (tpsAvgPct <= profile.tpsIdleAlertPct) {
            SystemDiagnosticCard(
                id = "tbi_ignition",
                title = "Ignição / Borboleta (TBI)",
                status = SystemHealthStatus.OK,
                valueSummary = formatted,
                diagnosis = "Abertura de borboleta em marcha lenta dentro do limite (<= 16%). Corpo limpo.",
                recommendation = "Manter troca regular de velas e filtro de ar.",
                earnedPoints = 15f,
                maxPoints = 15f
            )
        } else {
            SystemDiagnosticCard(
                id = "tbi_ignition",
                title = "Ignição / Borboleta (TBI)",
                status = SystemHealthStatus.ALERT,
                valueSummary = formatted,
                diagnosis = "TPS em marcha lenta acima de 16% indica carbonização no corpo de borboleta (TBI).",
                recommendation = "Realizar limpeza do TBI (descarbonização) e efetuar reset dos parâmetros autoadaptativos da ECU.",
                earnedPoints = 4f,
                maxPoints = 15f
            )
        }
    }

    /**
     * Computes weighted Overall Efficiency Score (0..100, clamped) with -15 pts penalty per active confirmed DTC.
     * Weights: Fuel Trim 25% + O2 25% + MAP 20% + Thermal 15% + TBI 15%.
     * // ECO-R11
     */
    fun computeOverallScore(cards: List<SystemDiagnosticCard>, confirmedDtcCount: Int): Int {
        val rawSum = cards.sumOf { it.earnedPoints.toDouble() }
        val penalty = confirmedDtcCount * 15.0
        return (rawSum - penalty).roundToInt().coerceIn(0, 100)
    }

    fun scoreTier(score: Int): ScoreTier = when {
        score >= 80 -> ScoreTier.GREEN
        score >= 50 -> ScoreTier.YELLOW
        else -> ScoreTier.RED
    }

    /**
     * Runs the complete diagnostic calculation over the collected samples.
     * // ECO-R06, ECO-R07, ECO-R08, ECO-R09, ECO-R10, ECO-R11
     */
    fun analyze(
        samples: List<EcoScanSample>,
        confirmedDtcs: List<String> = emptyList(),
        pendingDtcs: List<String> = emptyList(),
        profile: VehicleCalibrationProfile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX,
        isSimulation: Boolean = false,
        scenarioName: String? = null,
        preConditionCaveat: String? = null,
        durationSec: Int = 60,
        timestampUtcMs: Long = System.currentTimeMillis()
    ): EcoScanAnalysisResult {
        require(samples.isNotEmpty()) { "A análise requer ao menos uma amostra de telemetria." }

        val stftStats = statsOf(samples.map { it.stftPct })
        val ltftStats = statsOf(samples.map { it.ltftPct })
        val o2Stats = statsOf(samples.map { it.o2B1S1V })
        val mapStats = statsOf(samples.map { it.mapKpa })
        val ectStats = statsOf(samples.map { it.ectC })
        val tpsStats = statsOf(samples.map { it.tpsPct })
        val rpmStats = statsOf(samples.map { it.rpm.toFloat() })
        val timingStats = statsOf(samples.map { it.timingAdvanceDeg })
        val batteryStats = statsOf(samples.map { it.batteryV })

        val crossings = countO2Crossings(samples.map { it.o2B1S1V })
        val freqHz = calculateO2FrequencyHz(crossings, durationSec)

        val cards = listOf(
            evaluateFuelTrim(stftStats.avg, ltftStats.avg),
            evaluateO2Sensor(freqHz, crossings),
            evaluateMap(mapStats.avg, profile),
            evaluateThermal(ectStats.avg, profile),
            evaluateTbi(tpsStats.avg, timingStats.avg, profile)
        )

        val score = computeOverallScore(cards, confirmedDtcs.size)

        return EcoScanAnalysisResult(
            timestampUtcMs = timestampUtcMs,
            profileId = profile.id,
            profileName = profile.name,
            isSimulation = isSimulation,
            scenarioName = scenarioName,
            preConditionCaveat = preConditionCaveat,
            sampleCount = samples.size,
            durationSec = durationSec,
            fuelTrimTotalPct = stftStats.avg + ltftStats.avg,
            stftStats = stftStats,
            ltftStats = ltftStats,
            o2Crossings = crossings,
            o2FrequencyHz = freqHz,
            o2Stats = o2Stats,
            mapStats = mapStats,
            ectStats = ectStats,
            tpsStats = tpsStats,
            rpmStats = rpmStats,
            timingAdvanceStats = timingStats,
            batteryStats = batteryStats,
            confirmedDtcs = confirmedDtcs,
            pendingDtcs = pendingDtcs,
            systemCards = cards,
            scoreGeral = score,
            scoreTier = scoreTier(score)
        )
    }

    private fun statsOf(values: List<Float>): MetricStats {
        var min = Float.MAX_VALUE
        var max = -Float.MAX_VALUE
        var sum = 0.0
        for (v in values) {
            if (v < min) min = v
            if (v > max) max = v
            sum += v
        }
        return MetricStats(
            avg = (sum / values.size).toFloat(),
            min = min,
            max = max
        )
    }

    /**
     * Builds the telemetry JSON sent to the LLM specialist (pure Kotlin for JVM testability).
     * // ECO-R13
     */
    fun buildTelemetryJson(result: EcoScanAnalysisResult): String {
        fun esc(s: String): String = buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(c)
                }
            }
            append('"')
        }

        fun MetricStats.toJson(): String = String.format(
            Locale.US,
            "{\"media\": %.2f, \"min\": %.2f, \"max\": %.2f}",
            avg, min, max
        )

        fun listJson(items: List<String>): String =
            items.joinToString(", ", prefix = "[", postfix = "]") { esc(it) }

        val caveatLine = result.preConditionCaveat?.let { "  \"ressalva_pre_condicao\": ${esc(it)},\n" } ?: ""
        return buildString {
            append("{\n")
            append("  \"veiculo_perfil\": ${esc(result.profileName)},\n")
            append("  \"duracao_segundos\": ${result.durationSec},\n")
            append("  \"amostras\": ${result.sampleCount},\n")
            append("  \"modo_simulacao\": ${result.isSimulation},\n")
            append(caveatLine)
            append("  \"score_geral_0_100\": ${result.scoreGeral},\n")
            append(String.format(Locale.US, "  \"fuel_trim_total_pct\": %.2f,\n", result.fuelTrimTotalPct))
            append("  \"stft_b1_pct\": ${result.stftStats.toJson()},\n")
            append("  \"ltft_b1_pct\": ${result.ltftStats.toJson()},\n")
            append("  \"sonda_lambda_b1s1\": {\n")
            append("    \"cruzamentos_045v\": ${result.o2Crossings},\n")
            append(String.format(Locale.US, "    \"frequencia_hz\": %.3f,\n", result.o2FrequencyHz))
            append("    \"tensao_v\": ${result.o2Stats.toJson()}\n")
            append("  },\n")
            append("  \"map_coletor_kpa\": ${result.mapStats.toJson()},\n")
            append("  \"temperatura_arrefecimento_c\": ${result.ectStats.toJson()},\n")
            append("  \"tps_borboleta_pct\": ${result.tpsStats.toJson()},\n")
            append("  \"rpm\": ${result.rpmStats.toJson()},\n")
            append("  \"avanco_ignicao_graus\": ${result.timingAdvanceStats.toJson()},\n")
            append("  \"bateria_v\": ${result.batteryStats.toJson()},\n")
            append("  \"dtcs_confirmados\": ${listJson(result.confirmedDtcs)},\n")
            append("  \"dtcs_pendentes\": ${listJson(result.pendingDtcs)}\n")
            append("}")
        }
    }

    /**
     * Deterministic 100% offline technical report when no AI key or internet is available.
     * // ECO-R14
     */
    fun generateOfflineExpertFallback(result: EcoScanAnalysisResult): AiExpertAdvice {
        val alerts = result.systemCards.filter { it.status != SystemHealthStatus.OK }
        val sb = StringBuilder()

        sb.appendLine("1) Diagnóstico Principal:")
        if (alerts.isEmpty() && result.confirmedDtcs.isEmpty()) {
            sb.appendLine("O conjunto mecânico e de injeção eletrônica (${result.profileName}) apresenta excelente eficiência energética (Score ${result.scoreGeral}/100). Não há desvios relevantes de mistura, sonda ou vácuo.")
        } else {
            alerts.forEach { card ->
                sb.appendLine("• ${card.title} [${card.status.label}]: ${card.diagnosis}")
            }
            if (result.confirmedDtcs.isNotEmpty()) {
                sb.appendLine("• Códigos de falha ativos (DTCs): ${result.confirmedDtcs.joinToString(", ")}.")
            }
        }

        sb.appendLine()
        sb.appendLine("2) Prioridade de Verificação (Custo-Benefício):")
        if (alerts.isEmpty()) {
            sb.appendLine("• Manter plano preventivo padrão: filtro de ar, velas e uso de combustível de procedência confiável.")
        } else {
            alerts.forEachIndexed { idx, card ->
                sb.appendLine("${idx + 1}. ${card.recommendation}")
            }
        }

        sb.appendLine()
        sb.appendLine("3) O que fazer imediatamente:")
        if (result.systemCards.any { it.status == SystemHealthStatus.CRITICAL }) {
            sb.appendLine("ATENÇÃO: Há alerta crítico de temperatura. Evite rodar com o carro até inspecionar o sistema de arrefecimento.")
        } else if (alerts.isEmpty()) {
            sb.appendLine("Continue dirigindo suavemente com marchas adequadas e calibragem correta dos pneus para maximizar a economia.")
        } else {
            sb.appendLine("Evite acelerações bruscas até realizar a inspeção recomendada e utilize este relatório para comparação pós-manutenção.")
        }

        return AiExpertAdvice(
            providerName = "Diagnóstico Offline (Regras EcoScan)",
            modelName = "deterministico-v1",
            text = sb.toString().trim(),
            generatedAtUtcMs = System.currentTimeMillis(),
            isOfflineFallback = true
        )
    }
}
