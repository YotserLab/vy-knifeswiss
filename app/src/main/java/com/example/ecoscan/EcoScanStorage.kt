package com.example.ecoscan

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Room entity persisted in SQLCipher-encrypted AppDatabase for EcoScan reports and Before/After comparisons.
 * // ECO-R15
 */
@Entity(tableName = "ecoscan_reports")
data class EcoScanReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampUtcMs: Long,
    val profileId: String,
    val profileName: String,
    val isSimulation: Boolean,
    val scenarioName: String?,
    val preConditionCaveat: String?,
    val scoreGeral: Int,
    val fuelTrimTotalPct: Float,
    val o2FrequencyHz: Float,
    val o2Crossings: Int,
    val mapAvgKpa: Float,
    val ectAvgC: Float,
    val tpsAvgPct: Float,
    val rpmAvg: Float,
    val timingAvgDeg: Float,
    val batteryAvgV: Float,
    val confirmedDtcsCsv: String,
    val pendingDtcsCsv: String,
    val aiProvider: String?,
    val aiAdviceText: String?
)

@Dao
interface EcoScanDao {
    @Insert
    suspend fun insertReport(report: EcoScanReportEntity): Long

    @Query("SELECT * FROM ecoscan_reports ORDER BY timestampUtcMs DESC")
    fun getAllReports(): Flow<List<EcoScanReportEntity>>

    @Query("UPDATE ecoscan_reports SET aiProvider = :provider, aiAdviceText = :adviceText WHERE id = :reportId")
    suspend fun updateAiAdvice(reportId: Long, provider: String, adviceText: String)

    @Query("DELETE FROM ecoscan_reports WHERE id = :reportId")
    suspend fun deleteReport(reportId: Long)
}

fun EcoScanAnalysisResult.toEntity(advice: AiExpertAdvice?): EcoScanReportEntity = EcoScanReportEntity(
    id = id,
    timestampUtcMs = timestampUtcMs,
    profileId = profileId,
    profileName = profileName,
    isSimulation = isSimulation,
    scenarioName = scenarioName,
    preConditionCaveat = preConditionCaveat,
    scoreGeral = scoreGeral,
    fuelTrimTotalPct = fuelTrimTotalPct,
    o2FrequencyHz = o2FrequencyHz,
    o2Crossings = o2Crossings,
    mapAvgKpa = mapStats.avg,
    ectAvgC = ectStats.avg,
    tpsAvgPct = tpsStats.avg,
    rpmAvg = rpmStats.avg,
    timingAvgDeg = timingAdvanceStats.avg,
    batteryAvgV = batteryStats.avg,
    confirmedDtcsCsv = confirmedDtcs.joinToString(","),
    pendingDtcsCsv = pendingDtcs.joinToString(","),
    aiProvider = advice?.providerName,
    aiAdviceText = advice?.text
)
