package com.example.ui.screens.obd

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppDatabase
import com.example.ecoscan.*
import com.example.transport.BluetoothObdManager
import com.example.transport.ObdConnectionState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Automotive Dark Mode Palette (ECO-R01)
private val EcoBgDark = Color(0xFF0B0F14)
private val EcoCardDark = Color(0xFF141B24)
private val EcoCardBorder = Color(0xFF222E3D)
private val EcoGreen = Color(0xFF10B981)
private val EcoAmber = Color(0xFFF59E0B)
private val EcoRed = Color(0xFFEF4444)
private val EcoCyan = Color(0xFF06B6D4)
private val EcoTextPrimary = Color(0xFFF1F5F9)
private val EcoTextMuted = Color(0xFF94A3B8)

/**
 * EcoScan OBD2 Screen: 60s Flex-Fuel Energy Efficiency Diagnostics (Sandero 1.6 16V SCe).
 * // ECO-R01, ECO-R02, ECO-R03, ECO-R04, ECO-R05, ECO-R12, ECO-R13, ECO-R14, ECO-R15
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcoScanScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val obdManager = remember { BluetoothObdManager(context.applicationContext) }
    val collector = remember { EcoScanCollector(obdManager) }
    val ecoScanDao = remember { AppDatabase.getDatabase(context).ecoScanDao() }
    val savedReports by ecoScanDao.getAllReports().collectAsStateWithLifecycle(initialValue = emptyList())

    val obdConnState by obdManager.connectionState.collectAsStateWithLifecycle()
    val isObdConnected by obdManager.isConnected.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        onDispose {
            obdManager.disconnect()
        }
    }

    // Core UI State
    val profile = remember { VehicleCalibrationProfile.SANDERO_16_16V_SCE_FLEX } // ECO-R02
    var isSimulationMode by remember { mutableStateOf(false) }
    var selectedScenario by remember { mutableStateOf(SimulationScenario.HEALTHY) }
    var phase by remember { mutableStateOf(EcoScanPhase.IDLE) }

    var elapsedSec by remember { mutableIntStateOf(0) }
    var liveSample by remember { mutableStateOf<EcoScanSample?>(null) }
    var abortReason by remember { mutableStateOf<String?>(null) }
    var collectionJob by remember { mutableStateOf<Job?>(null) }

    var analysisResult by remember { mutableStateOf<EcoScanAnalysisResult?>(null) }
    var savedReportId by remember { mutableStateOf<Long?>(null) }

    // AI Specialist State (ECO-R12, ECO-R13, ECO-R14)
    var selectedAiProvider by remember { mutableStateOf(EcoScanAiClient.getSelectedProvider(context)) }
    var aiAdvice by remember { mutableStateOf<AiExpertAdvice?>(null) }
    var isAiLoading by remember { mutableStateOf(false) }

    // Dialogs
    var showBtDialog by remember { mutableStateOf(false) }
    var showWifiDialog by remember { mutableStateOf(false) }
    var showAiSettingsDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var pendingPreCheck by remember { mutableStateOf<PreConditionCheck?>(null) }

    val sourceType = when {
        isObdConnected -> TelemetrySourceType.ELM327_ACTIVE
        isSimulationMode -> TelemetrySourceType.SIMULATION_ACTIVE
        else -> TelemetrySourceType.DISCONNECTED
    }

    fun startGuidedCollection(caveat: String?) {
        phase = EcoScanPhase.COLLECTING
        elapsedSec = 0
        abortReason = null
        analysisResult = null
        aiAdvice = null
        savedReportId = null

        collectionJob?.cancel()
        collectionJob = scope.launch {
            val outcome = collector.runCollection(
                isSimulation = isSimulationMode && !isObdConnected,
                scenario = selectedScenario
            ) { sec, _, latest ->
                elapsedSec = sec
                liveSample = latest
            }

            when (outcome) {
                is EcoScanCollector.CollectionOutcome.Success -> {
                    val result = EcoScanCalculator.analyze(
                        samples = outcome.samples,
                        confirmedDtcs = outcome.confirmedDtcs,
                        pendingDtcs = outcome.pendingDtcs,
                        profile = profile,
                        isSimulation = isSimulationMode && !isObdConnected,
                        scenarioName = if (isSimulationMode && !isObdConnected) selectedScenario.displayName else null,
                        preConditionCaveat = caveat
                    )
                    // Persist automatically to encrypted Room DB (ECO-R15)
                    val insertedId = ecoScanDao.insertReport(result.toEntity(null))
                    savedReportId = insertedId
                    analysisResult = result.copy(id = insertedId)
                    aiAdvice = EcoScanCalculator.generateOfflineExpertFallback(result)
                    phase = EcoScanPhase.COMPLETED
                }
                is EcoScanCollector.CollectionOutcome.Aborted -> {
                    abortReason = outcome.reason
                    phase = EcoScanPhase.ABORTED
                }
            }
        }
    }

    fun triggerPreCheck() {
        if (sourceType == TelemetrySourceType.DISCONNECTED) {
            Toast.makeText(context, "Conecte um adaptador ELM327 ou ative o Modo Simulação.", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            phase = EcoScanPhase.PRE_CHECK
            val snap = collector.readCurrentSnapshot(
                isSimulation = isSimulationMode && !isObdConnected,
                scenario = selectedScenario
            )
            if (snap == null) {
                phase = EcoScanPhase.IDLE
                Toast.makeText(context, "Não foi possível ler os sensores iniciais da ECU.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            liveSample = snap
            val check = EcoScanCalculator.evaluatePreConditions(snap.ectC, snap.rpm, snap.speedKmh, profile)
            if (!check.canStart) {
                phase = EcoScanPhase.IDLE
                Toast.makeText(context, check.message, Toast.LENGTH_LONG).show()
            } else if (check.coldEngineWarning || check.unstableIdleWarning) {
                pendingPreCheck = check
            } else {
                startGuidedCollection(caveat = null)
            }
        }
    }

    Scaffold(
        containerColor = EcoBgDark,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = EcoCardDark,
                    titleContentColor = EcoTextPrimary
                ),
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = EcoTextPrimary)
                    }
                },
                title = {
                    Column {
                        Text("EcoScan OBD2", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(profile.name, fontSize = 11.sp, color = EcoCyan)
                    }
                },
                actions = {
                    IconButton(onClick = { showHistoryDialog = true }) {
                        Icon(Icons.Default.History, contentDescription = "Histórico e Comparação", tint = EcoTextPrimary)
                    }
                    IconButton(onClick = { showAiSettingsDialog = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Configurar IA", tint = EcoCyan)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ECO-R01: Explicit Simulation Mode Banner
            AnimatedVisibility(visible = sourceType == TelemetrySourceType.SIMULATION_ACTIVE) {
                Surface(
                    color = EcoAmber.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, EcoAmber, RoundedCornerShape(10.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Science, contentDescription = null, tint = EcoAmber, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "SIMULAÇÃO ATIVA: ${selectedScenario.displayName}",
                            color = EcoAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            // Connection & Source Selector Card
            ConnectionSourceCard(
                sourceType = sourceType,
                obdConnState = obdConnState,
                isSimulationMode = isSimulationMode,
                selectedScenario = selectedScenario,
                onConnectBluetooth = { showBtDialog = true },
                onConnectWifi = { showWifiDialog = true },
                onDisconnect = {
                    obdManager.disconnect()
                    isSimulationMode = false
                    phase = EcoScanPhase.IDLE
                },
                onToggleSimulation = { enabled ->
                    if (enabled) obdManager.disconnect()
                    isSimulationMode = enabled
                    phase = EcoScanPhase.IDLE
                },
                onSelectScenario = { selectedScenario = it }
            )

            // Main Action Area by Phase
            when (phase) {
                EcoScanPhase.IDLE, EcoScanPhase.PRE_CHECK -> {
                    HeroStartAnalysisCard(
                        enabled = sourceType != TelemetrySourceType.DISCONNECTED,
                        isChecking = phase == EcoScanPhase.PRE_CHECK,
                        onStartClick = { triggerPreCheck() }
                    )
                }

                EcoScanPhase.COLLECTING -> {
                    CollectingProgressCard(
                        elapsedSec = elapsedSec,
                        totalSec = EcoScanCollector.COLLECTION_DURATION_SEC,
                        sample = liveSample,
                        onAbort = {
                            collectionJob?.cancel()
                            phase = EcoScanPhase.ABORTED
                            abortReason = "Análise interrompida manualmente pelo usuário."
                        }
                    )
                }

                EcoScanPhase.ABORTED -> {
                    AbortedCard(
                        reason = abortReason ?: "Coleta abortada.",
                        onRetry = { triggerPreCheck() }
                    )
                }

                EcoScanPhase.COMPLETED -> {
                    analysisResult?.let { result ->
                        FinalReportSection(
                            result = result,
                            selectedAiProvider = selectedAiProvider,
                            aiAdvice = aiAdvice,
                            isAiLoading = isAiLoading,
                            onSelectAiProvider = { provider ->
                                selectedAiProvider = provider
                                EcoScanAiClient.setSelectedProvider(context, provider)
                            },
                            onConsultAi = {
                                scope.launch {
                                    isAiLoading = true
                                    val resp = EcoScanAiClient.requestExpertAdvice(context, selectedAiProvider, result)
                                    resp.onSuccess { adv ->
                                        aiAdvice = adv
                                        savedReportId?.let { rid ->
                                            ecoScanDao.updateAiAdvice(rid, adv.providerName, adv.text)
                                        }
                                    }
                                    isAiLoading = false
                                }
                            },
                            onOpenAiSettings = { showAiSettingsDialog = true },
                            onExportPdf = {
                                EcoScanPdfExporter.exportToPdf(context, result, aiAdvice)
                            },
                            onOpenCompare = { showHistoryDialog = true },
                            onNewAnalysis = { triggerPreCheck() }
                        )
                    }
                }
            }
        }
    }

    // Pre-Condition Confirmation Dialog (ECO-R03)
    pendingPreCheck?.let { check ->
        AlertDialog(
            onDismissRequest = {
                pendingPreCheck = null
                phase = EcoScanPhase.IDLE
            },
            containerColor = EcoCardDark,
            title = { Text("Atenção às Pré-Condições", color = EcoAmber, fontWeight = FontWeight.Bold) },
            text = {
                Text(check.message, color = EcoTextPrimary, fontSize = 14.sp)
            },
            confirmButton = {
                Button(
                    onClick = {
                        val caveat = buildString {
                            if (check.coldEngineWarning) append("Motor < 85°C (${check.ectC.toInt()}°C). ")
                            if (check.unstableIdleWarning) append("Marcha lenta fora de ${profile.idleRpmMin}-${profile.idleRpmMax} RPM (${check.rpm} RPM).")
                        }.trim()
                        pendingPreCheck = null
                        startGuidedCollection(caveat)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EcoAmber, contentColor = Color.Black)
                ) {
                    Text("Iniciar com Ressalva", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingPreCheck = null
                    phase = EcoScanPhase.IDLE
                }) {
                    Text("Aguardar", color = EcoTextMuted)
                }
            }
        )
    }

    // Paired Bluetooth Device Picker Dialog
    if (showBtDialog) {
        BluetoothDevicePickerDialog(
            obdManager = obdManager,
            onSelectAddress = { address ->
                showBtDialog = false
                isSimulationMode = false
                scope.launch {
                    val ok = obdManager.connect(address)
                    if (!ok) {
                        Toast.makeText(context, "Falha ao conectar no adaptador ELM327.", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = { showBtDialog = false }
        )
    }

    // Wi-Fi ELM327 Dialog
    if (showWifiDialog) {
        WifiElmDialog(
            onConnect = { host, port ->
                showWifiDialog = false
                isSimulationMode = false
                scope.launch {
                    val ok = obdManager.connectWifi(host, port)
                    if (!ok) {
                        Toast.makeText(context, "Falha ao conectar via Wi-Fi OBD2.", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = { showWifiDialog = false }
        )
    }

    // AI BYOK Settings Dialog (ECO-R12)
    if (showAiSettingsDialog) {
        AiSettingsDialog(
            selectedProvider = selectedAiProvider,
            onProviderChange = {
                selectedAiProvider = it
                EcoScanAiClient.setSelectedProvider(context, it)
            },
            onDismiss = { showAiSettingsDialog = false }
        )
    }

    // History & Before/After Comparison Dialog (ECO-R15)
    if (showHistoryDialog) {
        HistoryAndCompareDialog(
            reports = savedReports,
            onDelete = { id -> scope.launch { ecoScanDao.deleteReport(id) } },
            onDismiss = { showHistoryDialog = false }
        )
    }
}

@Composable
private fun ConnectionSourceCard(
    sourceType: TelemetrySourceType,
    obdConnState: ObdConnectionState,
    isSimulationMode: Boolean,
    selectedScenario: SimulationScenario,
    onConnectBluetooth: () -> Unit,
    onConnectWifi: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleSimulation: (Boolean) -> Unit,
    onSelectScenario: (SimulationScenario) -> Unit
) {
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoCardBorder, RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dotColor = when (sourceType) {
                        TelemetrySourceType.ELM327_ACTIVE -> EcoGreen
                        TelemetrySourceType.SIMULATION_ACTIVE -> EcoAmber
                        TelemetrySourceType.DISCONNECTED -> EcoRed
                    }
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(dotColor))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when (sourceType) {
                            TelemetrySourceType.ELM327_ACTIVE -> "ELM327 Conectado"
                            TelemetrySourceType.SIMULATION_ACTIVE -> "Modo Simulação"
                            TelemetrySourceType.DISCONNECTED -> "Desconectado (${obdConnState.name})"
                        },
                        color = EcoTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }

                if (sourceType != TelemetrySourceType.DISCONNECTED) {
                    TextButton(onClick = onDisconnect) {
                        Text("Desconectar", color = EcoRed, fontSize = 12.sp)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onConnectBluetooth,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoCyan)
                ) {
                    Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Bluetooth", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onConnectWifi,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoCyan)
                ) {
                    Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Wi-Fi", fontSize = 12.sp)
                }
                FilterChip(
                    selected = isSimulationMode,
                    onClick = { onToggleSimulation(!isSimulationMode) },
                    label = { Text("Simular", fontSize = 12.sp) },
                    leadingIcon = {
                        Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = EcoAmber.copy(alpha = 0.25f),
                        selectedLabelColor = EcoAmber,
                        selectedLeadingIconColor = EcoAmber
                    )
                )
            }

            if (isSimulationMode) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Cenário de Simulação:", color = EcoTextMuted, fontSize = 11.sp)
                    SimulationScenario.entries.forEach { scenario ->
                        val selected = selectedScenario == scenario
                        Surface(
                            color = if (selected) EcoAmber.copy(alpha = 0.14f) else EcoBgDark,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    1.dp,
                                    if (selected) EcoAmber else EcoCardBorder,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectScenario(scenario) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(scenario.displayName, color = EcoTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                Text(scenario.description, color = EcoTextMuted, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroStartAnalysisCard(
    enabled: Boolean,
    isChecking: Boolean,
    onStartClick: () -> Unit
) {
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoCardBorder, RoundedCornerShape(18.dp))
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Eco,
                contentDescription = null,
                tint = if (enabled) EcoGreen else EcoTextMuted,
                modifier = Modifier.size(52.dp)
            )
            Text(
                text = "Diagnóstico de Eficiência Energética",
                color = EcoTextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Deixe o motor aquecido (> 85°C), em marcha lenta (~750 RPM) e com o ar-condicionado desligado. Coleta de 10 PIDs + DTCs a cada 500ms.",
                color = EcoTextMuted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )

            Button(
                onClick = onStartClick,
                enabled = enabled && !isChecking,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EcoGreen,
                    contentColor = Color(0xFF042F2E),
                    disabledContainerColor = EcoCardBorder,
                    disabledContentColor = EcoTextMuted
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
            ) {
                if (isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = EcoTextPrimary)
                    Spacer(Modifier.width(10.dp))
                    Text("VERIFICANDO PRÉ-CONDIÇÕES...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("INICIAR ANÁLISE DE EFICIÊNCIA (60s)", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun CollectingProgressCard(
    elapsedSec: Int,
    totalSec: Int,
    sample: EcoScanSample?,
    onAbort: () -> Unit
) {
    val progress = (elapsedSec.toFloat() / totalSec.toFloat()).coerceIn(0f, 1f)
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoCyan.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(140.dp)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = EcoCardBorder,
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = EcoCyan,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${totalSec - elapsedSec}s", color = EcoTextPrimary, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                    Text("Coletando...", color = EcoCyan, fontSize = 11.sp)
                }
            }

            sample?.let { s ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    LiveStatPill("RPM", "${s.rpm}")
                    LiveStatPill("ECT", "${s.ectC.toInt()}°C")
                    LiveStatPill("MAP", "${s.mapKpa.toInt()} kPa")
                    LiveStatPill("TPS", String.format(Locale.US, "%.1f%%", s.tpsPct))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    LiveStatPill("STFT+LTFT", String.format(Locale.US, "%+.1f%%", s.stftPct + s.ltftPct))
                    LiveStatPill("O2 B1S1", String.format(Locale.US, "%.2f V", s.o2B1S1V))
                    LiveStatPill("Bat", String.format(Locale.US, "%.1f V", s.batteryV))
                }
            }

            OutlinedButton(
                onClick = onAbort,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoRed),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Abortar Coleta")
            }
        }
    }
}

@Composable
private fun LiveStatPill(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = EcoTextMuted, fontSize = 10.sp)
        Text(value, color = EcoTextPrimary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

@Composable
private fun AbortedCard(reason: String, onRetry: () -> Unit) {
    Surface(
        color = EcoRed.copy(alpha = 0.12f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoRed, RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = EcoRed)
                Spacer(Modifier.width(8.dp))
                Text("Coleta Abortada", color = EcoRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Text(reason, color = EcoTextPrimary, fontSize = 13.sp)
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = EcoCyan, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tentar Novamente", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FinalReportSection(
    result: EcoScanAnalysisResult,
    selectedAiProvider: AiProvider,
    aiAdvice: AiExpertAdvice?,
    isAiLoading: Boolean,
    onSelectAiProvider: (AiProvider) -> Unit,
    onConsultAi: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onExportPdf: () -> Unit,
    onOpenCompare: () -> Unit,
    onNewAnalysis: () -> Unit
) {
    val tierColor = when (result.scoreTier) {
        ScoreTier.GREEN -> EcoGreen
        ScoreTier.YELLOW -> EcoAmber
        ScoreTier.RED -> EcoRed
    }

    // Score Gauge Card (ECO-R15)
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tierColor.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("SCORE GERAL DE EFICIÊNCIA", color = EcoTextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)

            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(150.dp)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = EcoCardBorder,
                        startAngle = 135f,
                        sweepAngle = 270f,
                        useCenter = false,
                        style = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = tierColor,
                        startAngle = 135f,
                        sweepAngle = 270f * (result.scoreGeral / 100f),
                        useCenter = false,
                        style = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${result.scoreGeral}", color = tierColor, fontSize = 42.sp, fontWeight = FontWeight.ExtraBold)
                    Text(result.scoreTier.label.uppercase(), color = EcoTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            result.preConditionCaveat?.let { caveat ->
                Text("Ressalva: $caveat", color = EcoAmber, fontSize = 11.sp, textAlign = TextAlign.Center)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onExportPdf,
                    colors = ButtonDefaults.buttonColors(containerColor = EcoCyan, contentColor = Color.Black),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Exportar PDF", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onOpenCompare,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoTextPrimary),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CompareArrows, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Comparar", fontSize = 12.sp)
                }
            }
        }
    }

    // 5 Individual System Cards
    result.systemCards.forEach { card ->
        val statusColor = when (card.status) {
            SystemHealthStatus.OK -> EcoGreen
            SystemHealthStatus.ATTENTION -> EcoAmber
            SystemHealthStatus.ALERT, SystemHealthStatus.CRITICAL -> EcoRed
        }
        Surface(
            color = EcoCardDark,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, EcoCardBorder, RoundedCornerShape(14.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(card.title, color = EcoTextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Surface(
                        color = statusColor.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = card.status.label.uppercase(),
                            color = statusColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Text(card.valueSummary, color = EcoCyan, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Text(card.diagnosis, color = EcoTextPrimary, fontSize = 12.sp)
                Text("Recomendação: ${card.recommendation}", color = EcoTextMuted, fontSize = 11.sp)
            }
        }
    }

    // DTC & Electrical Summary Card
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoCardBorder, RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Códigos de Falha (DTCs) & Elétrica", color = EcoTextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                "Confirmados (Mode 03): ${result.confirmedDtcs.ifEmpty { listOf("Nenhum") }.joinToString(", ")}",
                color = if (result.confirmedDtcs.isEmpty()) EcoGreen else EcoRed,
                fontSize = 12.sp
            )
            Text(
                "Pendentes (Mode 07): ${result.pendingDtcs.ifEmpty { listOf("Nenhum") }.joinToString(", ")}",
                color = EcoTextMuted,
                fontSize = 12.sp
            )
            Text(
                String.format(Locale.US, "Tensão Bateria/Alternador: %.2f V | RPM médio: %.0f", result.batteryStats.avg, result.rpmStats.avg),
                color = EcoCyan,
                fontSize = 12.sp
            )
        }
    }

    // AI Specialist Card (ECO-R12, ECO-R13, ECO-R14)
    Surface(
        color = EcoCardDark,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EcoCyan.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = EcoCyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Especialista Automotivo IA", color = EcoTextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                TextButton(onClick = onOpenAiSettings) {
                    Text("Chaves API", color = EcoCyan, fontSize = 11.sp)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                AiProvider.entries.forEach { provider ->
                    FilterChip(
                        selected = selectedAiProvider == provider,
                        onClick = { onSelectAiProvider(provider) },
                        label = { Text(provider.displayName, fontSize = 11.sp) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Button(
                onClick = onConsultAi,
                enabled = !isAiLoading,
                colors = ButtonDefaults.buttonColors(containerColor = EcoGreen, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isAiLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.Black)
                    Spacer(Modifier.width(8.dp))
                    Text("Consultando ${selectedAiProvider.displayName}...", fontWeight = FontWeight.Bold)
                } else {
                    Text("Consultar ${selectedAiProvider.displayName} (ou Offline)", fontWeight = FontWeight.Bold)
                }
            }

            // ECO-R14: sem chave BYOK, copia o prompt completo para chat web externo
            val cardContext = LocalContext.current
            if (!EcoScanAiClient.hasConfiguredKey(cardContext, selectedAiProvider)) {
                OutlinedButton(
                    onClick = {
                        val prompt = EcoScanAiClient.buildExternalPrompt(result)
                        val cm = cardContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("ecoscan_prompt", prompt))
                        Toast.makeText(cardContext, "Prompt copiado — cole no ChatGPT, Gemini ou outra IA web", Toast.LENGTH_LONG).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoCyan)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copiar prompt p/ IA web", fontWeight = FontWeight.Bold)
                }
            }

            aiAdvice?.let { adv ->
                HorizontalDivider(color = EcoCardBorder)
                Text("${adv.providerName} (${adv.modelName})", color = EcoCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(adv.text, color = EcoTextPrimary, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }

    OutlinedButton(
        onClick = onNewAnalysis,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = EcoCyan)
    ) {
        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Nova Análise de 60s")
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun BluetoothDevicePickerDialog(
    obdManager: BluetoothObdManager,
    onSelectAddress: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val devices = remember { obdManager.getPairedDevices() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EcoCardDark,
        title = { Text("Adaptadores ELM327 Pareados", color = EcoTextPrimary) },
        text = {
            if (devices.isEmpty()) {
                Text(
                    "Nenhum dispositivo Bluetooth pareado encontrado ou permissão Bluetooth não concedida.",
                    color = EcoTextMuted,
                    fontSize = 13.sp
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(devices) { dev ->
                        Surface(
                            color = EcoBgDark,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectAddress(dev.address) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(dev.name ?: "Dispositivo OBD", color = EcoTextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(dev.address, color = EcoTextMuted, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Fechar", color = EcoCyan) }
        }
    )
}

@Composable
private fun WifiElmDialog(
    onConnect: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    var host by remember { mutableStateOf("192.168.0.10") }
    var portStr by remember { mutableStateOf("35000") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EcoCardDark,
        title = { Text("Conectar ELM327 Wi-Fi", color = EcoTextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("IP do adaptador") }, singleLine = true)
                OutlinedTextField(value = portStr, onValueChange = { portStr = it }, label = { Text("Porta (padrão 35000)") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(host.trim(), portStr.toIntOrNull() ?: 35000) }) {
                Text("Conectar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar", color = EcoTextMuted) }
        }
    )
}

@Composable
private fun AiSettingsDialog(
    selectedProvider: AiProvider,
    onProviderChange: (AiProvider) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var apiKeyInput by remember(selectedProvider) { mutableStateOf(EcoScanAiClient.getApiKey(context, selectedProvider)) }
    var showKey by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EcoCardDark,
        title = { Text("Chaves IA (Armazenamento Keystore)", color = EcoTextPrimary, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Escolha o provedor e informe sua chave BYOK (opcional — funciona 100% offline sem chave):", color = EcoTextMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    AiProvider.entries.forEach { p ->
                        FilterChip(
                            selected = selectedProvider == p,
                            onClick = { onProviderChange(p) },
                            label = { Text(p.displayName, fontSize = 11.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("API Key (${selectedProvider.displayName})") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                    }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    EcoScanAiClient.setApiKey(context, selectedProvider, apiKeyInput)
                    Toast.makeText(context, "Chave ${selectedProvider.displayName} salva com segurança.", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = EcoGreen, contentColor = Color.Black)
            ) {
                Text("Salvar", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Fechar", color = EcoTextMuted) }
        }
    )
}

@Composable
private fun HistoryAndCompareDialog(
    reports: List<EcoScanReportEntity>,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var beforeReport by remember { mutableStateOf<EcoScanReportEntity?>(null) }
    var afterReport by remember { mutableStateOf<EcoScanReportEntity?>(null) }
    val sdf = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EcoCardDark,
        title = { Text("Histórico & Comparação (Antes/Depois)", color = EcoTextPrimary, fontSize = 16.sp) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (beforeReport != null && afterReport != null) {
                    val b = beforeReport!!
                    val a = afterReport!!
                    val scoreDiff = a.scoreGeral - b.scoreGeral
                    Surface(
                        color = EcoBgDark,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, EcoCyan, RoundedCornerShape(10.dp))
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Evolução do Score: ${b.scoreGeral} → ${a.scoreGeral} (${if (scoreDiff >= 0) "+$scoreDiff" else "$scoreDiff"} pts)",
                                color = if (scoreDiff >= 0) EcoGreen else EcoRed,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(String.format(Locale.US, "Fuel Trim: %+.1f%% → %+.1f%%", b.fuelTrimTotalPct, a.fuelTrimTotalPct), color = EcoTextPrimary, fontSize = 11.sp)
                            Text(String.format(Locale.US, "Sonda Hz: %.2f → %.2f Hz", b.o2FrequencyHz, a.o2FrequencyHz), color = EcoTextPrimary, fontSize = 11.sp)
                            Text(String.format(Locale.US, "MAP: %.1f → %.1f kPa | ECT: %.1f → %.1f °C", b.mapAvgKpa, a.mapAvgKpa, b.ectAvgC, a.ectAvgC), color = EcoTextPrimary, fontSize = 11.sp)
                            Text(String.format(Locale.US, "TPS Lenta: %.1f%% → %.1f%%", b.tpsAvgPct, a.tpsAvgPct), color = EcoTextPrimary, fontSize = 11.sp)
                        }
                    }
                } else {
                    Text("Toque em dois relatórios para comparar Antes vs Depois.", color = EcoTextMuted, fontSize = 12.sp)
                }

                if (reports.isEmpty()) {
                    Text("Nenhuma análise salva ainda.", color = EcoTextMuted, fontSize = 13.sp)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(reports, key = { it.id }) { rep ->
                            val isBefore = beforeReport?.id == rep.id
                            val isAfter = afterReport?.id == rep.id
                            Surface(
                                color = EcoBgDark,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        1.dp,
                                        when {
                                            isBefore -> EcoAmber
                                            isAfter -> EcoGreen
                                            else -> EcoCardBorder
                                        },
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        when {
                                            beforeReport == null -> beforeReport = rep
                                            afterReport == null && rep.id != beforeReport?.id -> afterReport = rep
                                            else -> {
                                                beforeReport = rep
                                                afterReport = null
                                            }
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val tag = when {
                                            isBefore -> "[ANTES] "
                                            isAfter -> "[DEPOIS] "
                                            else -> ""
                                        }
                                        Text(
                                            "${tag}Score ${rep.scoreGeral}/100 • ${sdf.format(Date(rep.timestampUtcMs))}",
                                            color = EcoTextPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                        Text(
                                            String.format(Locale.US, "FT %+.1f%% | O2 %.2fHz | MAP %.0fkPa", rep.fuelTrimTotalPct, rep.o2FrequencyHz, rep.mapAvgKpa),
                                            color = EcoTextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    IconButton(onClick = { onDelete(rep.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Apagar", tint = EcoRed, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Fechar", color = EcoCyan) }
        }
    )
}
