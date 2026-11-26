package com.example.ecoscan

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates an A4 PDF diagnostic report for EcoScan OBD2 and triggers Android share intent.
 * // ECO-R15
 */
object EcoScanPdfExporter {

    fun exportToPdf(
        context: Context,
        result: EcoScanAnalysisResult,
        advice: AiExpertAdvice?
    ): File? {
        return runCatching {
            val document = PdfDocument()
            var pageNum = 1
            var page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNum).create())
            var canvas = page.canvas

            val titlePaint = Paint().apply {
                color = Color.rgb(15, 23, 42)
                textSize = 18f
                isFakeBoldText = true
            }
            val headerPaint = Paint().apply {
                color = Color.rgb(30, 41, 59)
                textSize = 13f
                isFakeBoldText = true
            }
            val bodyPaint = Paint().apply {
                color = Color.rgb(51, 65, 85)
                textSize = 10.5f
            }
            val mutedPaint = Paint().apply {
                color = Color.rgb(100, 116, 139)
                textSize = 9.5f
            }
            val scorePaint = Paint().apply {
                color = when (result.scoreTier) {
                    ScoreTier.GREEN -> Color.rgb(22, 163, 74)
                    ScoreTier.YELLOW -> Color.rgb(217, 119, 6)
                    ScoreTier.RED -> Color.rgb(220, 38, 38)
                }
                textSize = 26f
                isFakeBoldText = true
            }

            var y = 46f
            val x = 36f
            val maxLineWidth = 520f

            fun ensureSpace(needed: Float) {
                if (y + needed > 800f) {
                    document.finishPage(page)
                    pageNum++
                    page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, pageNum).create())
                    canvas = page.canvas
                    y = 46f
                }
            }

            fun drawWrapped(text: String, paint: Paint, lineHeight: Float = 14f) {
                for (paragraph in text.split("\n")) {
                    val words = paragraph.split(" ")
                    var line = ""
                    for (w in words) {
                        val test = if (line.isEmpty()) w else "$line $w"
                        if (paint.measureText(test) > maxLineWidth) {
                            ensureSpace(lineHeight)
                            canvas.drawText(line, x, y, paint)
                            y += lineHeight
                            line = w
                        } else {
                            line = test
                        }
                    }
                    if (line.isNotEmpty()) {
                        ensureSpace(lineHeight)
                        canvas.drawText(line, x, y, paint)
                        y += lineHeight
                    }
                }
            }

            val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
            canvas.drawText("Relatório EcoScan OBD2 — Eficiência Energética", x, y, titlePaint)
            y += 20f
            canvas.drawText("Veículo: ${result.profileName} | Data: ${sdf.format(Date(result.timestampUtcMs))}", x, y, mutedPaint)
            y += 14f
            if (result.isSimulation) {
                canvas.drawText("MODO SIMULAÇÃO (${result.scenarioName ?: "Demo"})", x, y, mutedPaint)
                y += 14f
            }
            result.preConditionCaveat?.let {
                drawWrapped("Ressalva: $it", mutedPaint, 13f)
            }

            y += 14f
            canvas.drawText("SCORE GERAL DE EFICIÊNCIA: ${result.scoreGeral}/100 (${result.scoreTier.label})", x, y, scorePaint)
            y += 26f

            canvas.drawText("Resumo por Sistema", x, y, headerPaint)
            y += 16f
            for (card in result.systemCards) {
                ensureSpace(44f)
                canvas.drawText("• ${card.title} [${card.status.label}] — ${card.valueSummary}", x, y, headerPaint)
                y += 14f
                drawWrapped("  ${card.diagnosis}", bodyPaint, 13f)
                drawWrapped("  Recomendação: ${card.recommendation}", mutedPaint, 12f)
                y += 6f
            }

            ensureSpace(45f)
            y += 8f
            canvas.drawText("Telemetria Coletada (${result.sampleCount} amostras / ${result.durationSec}s)", x, y, headerPaint)
            y += 15f
            drawWrapped(
                String.format(
                    Locale.US,
                    "RPM médio: %.0f | Bateria: %.2f V | Avanço Ignição: %.1f° | DTCs Confirmados: %s | Pendentes: %s",
                    result.rpmStats.avg,
                    result.batteryStats.avg,
                    result.timingAdvanceStats.avg,
                    result.confirmedDtcs.ifEmpty { listOf("Nenhum") }.joinToString(", "),
                    result.pendingDtcs.ifEmpty { listOf("Nenhum") }.joinToString(", ")
                ),
                bodyPaint
            )

            if (advice != null) {
                ensureSpace(40f)
                y += 12f
                canvas.drawText("Parecer Técnico (${advice.providerName} — ${advice.modelName})", x, y, headerPaint)
                y += 16f
                drawWrapped(advice.text, bodyPaint, 14f)
            }

            document.finishPage(page)

            val fileName = "EcoScan_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(result.timestampUtcMs))}.pdf"
            val outFile = File(context.cacheDir, fileName)
            FileOutputStream(outFile).use { document.writeTo(it) }
            document.close()

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Compartilhar Relatório EcoScan PDF"))
            outFile
        }.getOrNull()
    }
}
