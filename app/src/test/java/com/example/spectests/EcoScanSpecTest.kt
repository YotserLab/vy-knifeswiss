package com.example.spectests

import com.example.ecoscan.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcoScanSpecTest {

    // ECO-R01: dark mode + ELM327 Bluetooth ou Modo Simulação explícito com banner e 3 cenários
    @Test
    fun test_ECO_R01_simulation_scenarios_and_banner() {
        assertEquals(3, SimulationScenario.entries.size)
        val screenSrc = src("com/example/ui/screens/obd/EcoScanScreen.kt")
        assertTrue(screenSrc.contains("SIMULAÇÃO ATIVA"))
        assertTrue(screenSrc.contains("EcoBgDark"))
    }

    // ECO-R02: perfil padrão calibrado para Renault Sandero Stepway 1.6 16V SCe Flex
    @Test
    fun test_ECO_R02_sandero_calibration_profile() {
        val profile = VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX
        assertTrue(profile.name.contains("Sandero"))
        assertEquals(750, profile.targetIdleRpm)
        assertEquals(650, profile.idleRpmMin)
        assertEquals(950, profile.idleRpmMax)
    }

    // ECO-R03: pré-condição bloqueia se speed > 0; alerta com ressalva se ECT < 85°C ou RPM fora
    @Test
    fun test_ECO_R03_preconditions_block_movement_and_warn_cold() {
        val moving = EcoScanCalculator.evaluatePreConditions(ectC = 90f, rpm = 750, speedKmh = 12)
        assertFalse(moving.canStart)
        assertTrue(moving.blockedByMovement)

        val cold = EcoScanCalculator.evaluatePreConditions(ectC = 65f, rpm = 750, speedKmh = 0)
        assertTrue(cold.canStart)
        assertTrue(cold.coldEngineWarning)

        val ideal = EcoScanCalculator.evaluatePreConditions(ectC = 92f, rpm = 750, speedKmh = 0)
        assertTrue(ideal.canStart)
        assertFalse(ideal.coldEngineWarning)
        assertFalse(ideal.unstableIdleWarning)
    }

    // ECO-R04: coleta dura 60s a cada 500ms com os 10 PIDs e DTCs Mode 03/07
    @Test
    fun test_ECO_R04_collection_duration_and_pids() {
        assertEquals(60, EcoScanCollector.COLLECTION_DURATION_SEC)
        assertEquals(500L, EcoScanCollector.POLL_INTERVAL_MS)
        assertEquals(120, EcoScanCollector.TOTAL_TICKS)
        val obdSrc = src("com/example/transport/BluetoothObdManager.kt")
        listOf("0105", "0106", "0107", "010B", "010C", "010D", "010E", "0111", "0114", "0142").forEach { pid ->
            assertTrue("Missing PID $pid", obdSrc.contains(pid))
        }
    }

    // ECO-R05: queda de conexão, cancelamento ou movimento aborta coleta e descarta amostras
    @Test
    fun test_ECO_R05_abort_on_movement_or_disconnect() {
        val collectorSrc = src("com/example/ecoscan/EcoScanCollector.kt")
        assertTrue(collectorSrc.contains("sample.speedKmh > 0"))
        assertTrue(collectorSrc.contains("samples.clear()"))
        assertTrue(collectorSrc.contains("CollectionOutcome.Aborted"))
    }

    // ECO-R06: FuelTrimTotal = média(STFT) + média(LTFT)
    @Test
    fun test_ECO_R06_fuel_trim_total_thresholds() {
        assertEquals(SystemHealthStatus.OK, EcoScanCalculator.evaluateFuelTrim(1.5f, 2.0f).status)
        assertEquals(SystemHealthStatus.ATTENTION, EcoScanCalculator.evaluateFuelTrim(3.0f, 3.0f).status)
        val lean = EcoScanCalculator.evaluateFuelTrim(4.0f, 5.0f)
        assertEquals(SystemHealthStatus.ALERT, lean.status)
        assertTrue(lean.valueSummary.contains("Pobre"))
        val rich = EcoScanCalculator.evaluateFuelTrim(-4.5f, -4.0f)
        assertEquals(SystemHealthStatus.ALERT, rich.status)
        assertTrue(rich.valueSummary.contains("Rica"))
    }

    // ECO-R07: Sonda Lambda B1S1 cruzamentos de 0,45V (<0,2V a >0,7V) e Hz = cruz/2/60
    @Test
    fun test_ECO_R07_o2_sensor_crossings_and_hz() {
        // 96 crossings in 60s = 0.80 Hz (ideal >= 0.80 Hz)
        val idealWave = (0 until 194).map { if (it % 2 == 0) 0.12f else 0.84f }
        val crossings = EcoScanCalculator.countO2Crossings(idealWave)
        assertTrue(crossings >= 96)
        val hz = EcoScanCalculator.calculateO2FrequencyHz(96, 60)
        assertEquals(0.80f, hz, 0.001f)
        assertEquals(SystemHealthStatus.OK, EcoScanCalculator.evaluateO2Sensor(hz, 96).status)

        val slow = EcoScanCalculator.evaluateO2Sensor(0.35f, 42)
        assertEquals(SystemHealthStatus.ALERT, slow.status)
        assertTrue(slow.diagnosis.contains("Lenta/Cansada"))
    }

    // ECO-R08: MAP em marcha lenta ideal 26-35 kPa; > 38 kPa alerta
    @Test
    fun test_ECO_R08_map_idle_vacuum_thresholds() {
        assertEquals(SystemHealthStatus.OK, EcoScanCalculator.evaluateMap(31f).status)
        assertEquals(SystemHealthStatus.ATTENTION, EcoScanCalculator.evaluateMap(36.5f).status)
        assertEquals(SystemHealthStatus.ALERT, EcoScanCalculator.evaluateMap(41f).status)
    }

    // ECO-R09: ECT ideal 88-99°C; <82°C termostática aberta; >=105°C crítico
    @Test
    fun test_ECO_R09_ect_thermal_stability() {
        assertEquals(SystemHealthStatus.OK, EcoScanCalculator.evaluateThermal(92f).status)
        val openThermostat = EcoScanCalculator.evaluateThermal(76f)
        assertEquals(SystemHealthStatus.ALERT, openThermostat.status)
        assertTrue(openThermostat.diagnosis.contains("termostática"))
        assertEquals(SystemHealthStatus.CRITICAL, EcoScanCalculator.evaluateThermal(106f).status)
    }

    // ECO-R10: TPS marcha lenta <= 16% ideal; > 16% alerta limpeza do TBI
    @Test
    fun test_ECO_R10_tbi_tps_threshold() {
        assertEquals(SystemHealthStatus.OK, EcoScanCalculator.evaluateTbi(12.5f, 9.5f).status)
        val dirtyTbi = EcoScanCalculator.evaluateTbi(18.5f, 10.0f)
        assertEquals(SystemHealthStatus.ALERT, dirtyTbi.status)
        assertTrue(dirtyTbi.recommendation.contains("TBI"))
    }

    // ECO-R11: Score 0-100 ponderado (25/25/20/15/15) menos 15 pts por DTC confirmado ativo com clamp
    @Test
    fun test_ECO_R11_weighted_score_and_dtc_penalty_clamp() {
        val healthySamples = (0 until 120).map { EcoScanSimulator.generateSample(SimulationScenario.HEALTHY, it) }
        val healthyResult = EcoScanCalculator.analyze(healthySamples)
        assertTrue(healthyResult.scoreGeral >= 80)
        assertEquals(ScoreTier.GREEN, healthyResult.scoreTier)

        val penalized = EcoScanCalculator.analyze(healthySamples, confirmedDtcs = listOf("P0171", "P0133"))
        assertEquals((healthyResult.scoreGeral - 30).coerceIn(0, 100), penalized.scoreGeral)

        val clampedZero = EcoScanCalculator.analyze(healthySamples, confirmedDtcs = List(10) { "P010$it" })
        assertEquals(0, clampedZero.scoreGeral)
        assertEquals(ScoreTier.RED, clampedZero.scoreTier)
    }

    // ECO-R12: IA multi-provedor Groq, Mistral, DeepSeek e Gemini via SecurePrefs
    @Test
    fun test_ECO_R12_ai_providers_and_secure_prefs() {
        val names = AiProvider.entries.map { it.displayName }
        assertTrue(names.containsAll(listOf("Groq", "Mistral", "DeepSeek", "Gemini")))
        val aiSrc = src("com/example/ecoscan/EcoScanAiClient.kt")
        assertTrue(aiSrc.contains("SecurePrefs"))
    }

    // ECO-R13: JSON telemétrico agregado + System Prompt específico
    @Test
    fun test_ECO_R13_telemetry_json_and_system_prompt() {
        val samples = (0 until 120).map { EcoScanSimulator.generateSample(SimulationScenario.LEAN_AIR_LEAK_SLOW_O2, it) }
        val result = EcoScanCalculator.analyze(samples, confirmedDtcs = listOf("P0171"))
        val json = EcoScanCalculator.buildTelemetryJson(result)
        assertTrue(json.contains("fuel_trim_total_pct"))
        assertTrue(json.contains("frequencia_hz"))
        assertTrue(json.contains("P0171"))
        assertTrue(EcoScanAiClient.SYSTEM_PROMPT.contains("engenheiro especialista em injeção eletrônica"))
    }

    // ECO-R14: fallback determinístico 100% offline + botão copiar prompt p/ chat web
    @Test
    fun test_ECO_R14_copy_external_prompt() {
        val s = src("com/example/ecoscan/EcoScanAiClient.kt")
        assertTrue(s.contains("buildExternalPrompt"))
        assertTrue(srcContains("com/example/ui/screens/obd/EcoScanScreen.kt", "buildExternalPrompt"))
    }

    @Test
    fun test_ECO_R14_offline_fallback_diagnostic() {
        val samples = (0 until 120).map { EcoScanSimulator.generateSample(SimulationScenario.DIRTY_TBI_OPEN_THERMOSTAT, it) }
        val result = EcoScanCalculator.analyze(samples, confirmedDtcs = listOf("P0128"))
        val fallback = EcoScanCalculator.generateOfflineExpertFallback(result)
        assertTrue(fallback.isOfflineFallback)
        assertNotNull(fallback.text)
        assertTrue(fallback.text.contains("Diagnóstico Principal"))
        assertTrue(fallback.text.contains("P0128"))
    }

    // ECO-R15: persistência Room cifrada, medidor Verde/Amarelo/Vermelho, PDF e comparação Antes vs Depois
    @Test
    fun test_ECO_R15_persistence_pdf_and_tier_thresholds() {
        assertEquals(ScoreTier.GREEN, EcoScanCalculator.scoreTier(80))
        assertEquals(ScoreTier.YELLOW, EcoScanCalculator.scoreTier(79))
        assertEquals(ScoreTier.YELLOW, EcoScanCalculator.scoreTier(50))
        assertEquals(ScoreTier.RED, EcoScanCalculator.scoreTier(49))

        assertTrue(srcContains("com/example/data/AppDatabase.kt", "EcoScanReportEntity::class"))
        assertTrue(srcContains("com/example/ecoscan/EcoScanPdfExporter.kt", "PdfDocument"))
        assertTrue(srcContains("com/example/ui/screens/obd/EcoScanScreen.kt", "HistoryAndCompareDialog"))
    }
}
