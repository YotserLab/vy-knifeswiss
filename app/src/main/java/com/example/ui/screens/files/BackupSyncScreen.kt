package com.example.ui.screens.files
import com.example.ui.screens.system.CloudProvider
import com.example.ui.screens.system.CloudSyncManager
import com.example.ui.screens.system.CloudTokenStore

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import com.example.R
import com.example.Res
import com.example.transport.ObdSessionEntity
import com.example.transport.ObdLogEntryEntity
import com.example.ecoscan.EcoScanReportEntity
import com.example.utils.ToolStateStore
import com.example.utils.crypto.VaultCrypto
import com.example.utils.crypto.TotpSecretCrypto

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSyncScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember { AppDatabase.getDatabase(context) }
    val kanbanDao = remember { database.kanbanDao() }
    val alarmDao = remember { database.smartAlarmDao() }
    val calendarPrefs = remember { context.getSharedPreferences("calendar_backup_prefs", Context.MODE_PRIVATE) }
    val historyDao = remember { database.historyDao() }
    // BAK-R01: DAOs das demais tabelas exportáveis
    val shoppingDao = remember { database.shoppingDao() }
    val playlistDao = remember { database.playlistDao() }
    val obdDao = remember { database.obdDao() }
    val ecoScanDao = remember { database.ecoScanDao() }
    val vaultDao = remember { database.vaultDao() }
    val totpDao = remember { database.totpDao() }

    // Backup & Restore state variables
    var backupJsonPreview by remember { mutableStateOf("") }
    var inputRestoreJson by remember { mutableStateOf("") }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var currentBackupLocalPath by remember { mutableStateOf("") }

    // Toggle options for backup content selective matching
    var includeKanban by remember { mutableStateOf(true) }
    var includeAlarms by remember { mutableStateOf(true) }
    var includeCalendar by remember { mutableStateOf(true) }
    var includeShopping by remember { mutableStateOf(true) }
    var includePlaylists by remember { mutableStateOf(true) }
    var includeObd by remember { mutableStateOf(true) }
    var includeToolState by remember { mutableStateOf(true) }
    var includeHistory by remember { mutableStateOf(true) }
    // BAK-R03/R05: cofre/2FA entram só como blob cifrado por PIN
    var includeVault by remember { mutableStateOf(false) }
    var vaultPinForBackup by remember { mutableStateOf<String?>(null) }
    var vaultPinInput by remember { mutableStateOf("") }
    var showVaultPinDialog by remember { mutableStateOf(false) }
    var pendingVaultAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    // BAK-R05: exige PIN do cofre verificado antes de tocar em segredos
    fun withVaultPinIfNeeded(needsVault: Boolean, action: () -> Unit) {
        if (needsVault && vaultPinForBackup == null) {
            pendingVaultAction = action
            vaultPinInput = ""
            showVaultPinDialog = true
        } else action()
    }

    // Cloud sync state
    val tokenStore = remember { CloudTokenStore(context) }
    val syncLogList = remember { mutableStateListOf<String>() }
    var activeSyncProvider by remember { mutableStateOf<CloudProvider?>(null) }
    var connectedProviders by remember { mutableStateOf(CloudProvider.entries.filter { tokenStore.isConnected(it) }) }

    fun refreshConnected() { connectedProviders = CloudProvider.entries.filter { tokenStore.isConnected(it) } }

    val backupHistoryList by historyDao.getAllLogs().collectAsState(initial = emptyList())
    val filteredBackups = remember(backupHistoryList) {
        backupHistoryList.filter { it.toolName == "BACKUP_PAYLOAD" }
    }

    LaunchedEffect(Unit) {
        syncLogList.add(Res.get(R.string.sistema_console_de_sincronizacao_inicial))
        syncLogList.add(Res.get(R.string.info_providers_disponiveis_google_drive))
        syncLogList.add(Res.get(R.string.info_conectados_x, connectedProviders.map { it.label }.ifEmpty { listOf(Res.get(R.string.nenhum)) }.joinToString(", ")))
    }

    // Detects browser return after OAuth — polls every 1s for up to 60s
    LaunchedEffect(Unit) {
        repeat(60) {
            delay(1000)
            val updated = CloudProvider.entries.filter { tokenStore.isConnected(it) }
            if (updated != connectedProviders) {
                connectedProviders = updated
                val newlyConnected = updated - connectedProviders.toSet()
                newlyConnected.forEach { p -> syncLogList.add(Res.get(R.string.ok_x_conectado_sucesso, p.label)) }
            }
        }
    }

    // Export complete settings package to a JSON string
    suspend fun generateBackupJsonString(): String {
        val rootObj = JSONObject()
        rootObj.put("backup_version", 3)
        rootObj.put("timestamp", System.currentTimeMillis())
        rootObj.put("device_info", android.os.Build.MODEL)

        // 1. Kanban Columns & Notes
        if (includeKanban) {
            val columnsList = kanbanDao.getAllColumns().first()
            val notesList = kanbanDao.getAllNotes().first()

            val colsArray = JSONArray()
            for (col in columnsList) {
                colsArray.put(JSONObject().apply {
                    put("id", col.id)
                    put("name", col.name)
                    put("position", col.position)
                })
            }
            rootObj.put("kanban_columns", colsArray)

            val notesArray = JSONArray()
            for (note in notesList) {
                notesArray.put(JSONObject().apply {
                    put("id", note.id)
                    put("title", note.title)
                    put("content", note.content)
                    put("columnId", note.columnId)
                    put("position", note.position)
                    put("colorHex", note.colorHex)
                    put("timestamp", note.timestamp)
                })
            }
            rootObj.put("kanban_notes", notesArray)
        }

        // 2. Alarms
        if (includeAlarms) {
            val alarmsList = alarmDao.getAllAlarms().first()
            val alarmsArray = JSONArray()
            for (al in alarmsList) {
                alarmsArray.put(JSONObject().apply {
                    put("id", al.id)
                    put("hour", al.hour)
                    put("minute", al.minute)
                    put("isEnabled", al.isEnabled)
                    put("label", al.label)
                    put("soundName", al.soundName)
                    put("isGradualVolume", al.isGradualVolume)
                    put("snoozeMinutes", al.snoozeMinutes)
                    put("maxSnoozeCount", al.maxSnoozeCount)
                })
            }
            rootObj.put("smart_alarms", alarmsArray)
        }

        // 3. Calendar backup entries
        if (includeCalendar) {
            val calendarArray = JSONArray()
            val keys = calendarPrefs.all
            for ((key, value) in keys) {
                if (key.startsWith("evt_")) {
                    val parts = (value as? String)?.split("||") ?: emptyList()
                    if (parts.size >= 4) {
                        calendarArray.put(JSONObject().apply {
                            put("key", key)
                            put("title", parts[0])
                            put("description", parts[1])
                            put("dateString", parts[2])
                            put("timeString", parts[3])
                            put("calendarName", parts.getOrNull(4) ?: Res.get(R.string.calendario_offline))
                        })
                    }
                }
            }
            rootObj.put("calendar_events", calendarArray)
        }

        // BAK-R01: 4. Shopping lists + items
        if (includeShopping) {
            val lists = shoppingDao.getAllLists().first()
            val listsArray = JSONArray()
            val itemsArray = JSONArray()
            for (list in lists) {
                listsArray.put(JSONObject().apply {
                    put("id", list.id)
                    put("title", list.title)
                    put("timestamp", list.timestamp)
                })
                for (item in shoppingDao.getItemsForList(list.id).first()) {
                    itemsArray.put(JSONObject().apply {
                        put("id", item.id)
                        put("listId", item.listId)
                        put("name", item.name)
                        put("isChecked", item.isChecked)
                    })
                }
            }
            rootObj.put("shopping_lists", listsArray)
            rootObj.put("shopping_items", itemsArray)
        }

        // BAK-R01: 5. Media playlists + items
        if (includePlaylists) {
            val playlists = playlistDao.getAllPlaylists().first()
            val plArray = JSONArray()
            val plItemsArray = JSONArray()
            for (pl in playlists) {
                plArray.put(JSONObject().apply {
                    put("id", pl.id)
                    put("name", pl.name)
                    put("description", pl.description)
                    put("timestamp", pl.timestamp)
                })
                for (item in playlistDao.getItemsForPlaylistSync(pl.id)) {
                    plItemsArray.put(JSONObject().apply {
                        put("id", item.id)
                        put("playlistId", item.playlistId)
                        put("name", item.name)
                        put("path", item.path)
                        put("size", item.size)
                        put("type", item.type)
                        put("isLocal", item.isLocal)
                    })
                }
            }
            rootObj.put("media_playlists", plArray)
            rootObj.put("playlist_items", plItemsArray)
        }

        // BAK-R01: 6. OBD sessions + log entries + EcoScan reports
        if (includeObd) {
            val sessions = obdDao.getAllSessions().first()
            val sessArray = JSONArray()
            val logsArray = JSONArray()
            for (s in sessions) {
                sessArray.put(JSONObject().apply {
                    put("id", s.id)
                    put("startTimeMs", s.startTimeMs)
                    put("endTimeMs", s.endTimeMs)
                    put("vehicleName", s.vehicleName)
                    put("maxRpm", s.maxRpm)
                    put("maxSpeedKmh", s.maxSpeedKmh)
                    put("distanceKm", s.distanceKm.toDouble())
                    put("fuelConsumedL", s.fuelConsumedL.toDouble())
                })
                for (e in obdDao.getLogsForSession(s.id)) {
                    logsArray.put(JSONObject().apply {
                        put("sessionId", e.sessionId)
                        put("timestampMs", e.timestampMs)
                        put("rpm", e.rpm)
                        put("speedKmh", e.speedKmh)
                        put("engineLoadPct", e.engineLoadPct.toDouble())
                        put("coolantTempC", e.coolantTempC)
                        put("voltage", e.voltage.toDouble())
                    })
                }
            }
            rootObj.put("obd_sessions", sessArray)
            rootObj.put("obd_log_entries", logsArray)

            val reports = ecoScanDao.getAllReports().first()
            val repArray = JSONArray()
            for (r in reports) {
                repArray.put(JSONObject().apply {
                    put("id", r.id)
                    put("timestampUtcMs", r.timestampUtcMs)
                    put("profileId", r.profileId)
                    put("profileName", r.profileName)
                    put("isSimulation", r.isSimulation)
                    put("scenarioName", r.scenarioName)
                    put("preConditionCaveat", r.preConditionCaveat)
                    put("scoreGeral", r.scoreGeral)
                    put("fuelTrimTotalPct", r.fuelTrimTotalPct.toDouble())
                    put("o2FrequencyHz", r.o2FrequencyHz.toDouble())
                    put("o2Crossings", r.o2Crossings)
                    put("mapAvgKpa", r.mapAvgKpa.toDouble())
                    put("ectAvgC", r.ectAvgC.toDouble())
                    put("tpsAvgPct", r.tpsAvgPct.toDouble())
                    put("rpmAvg", r.rpmAvg.toDouble())
                    put("timingAvgDeg", r.timingAvgDeg.toDouble())
                    put("batteryAvgV", r.batteryAvgV.toDouble())
                    put("confirmedDtcsCsv", r.confirmedDtcsCsv)
                    put("pendingDtcsCsv", r.pendingDtcsCsv)
                    put("aiProvider", r.aiProvider)
                    put("aiAdviceText", r.aiAdviceText)
                })
            }
            rootObj.put("ecoscan_reports", repArray)
        }

        // BAK-R03/R05: cofre/TOTP só como blob cifrado por PIN — plaintext
        // nunca toca o JSON externo.
        if (includeVault && !vaultPinForBackup.isNullOrEmpty()) {
            val pin = vaultPinForBackup!!
            val inner = JSONObject()
            val entriesArr = JSONArray()
            for (e in vaultDao.getAll().first()) {
                entriesArr.put(JSONObject().apply {
                    put("title", e.title)
                    put("username", e.username)
                    put("password", VaultCrypto.decrypt(e.encryptedPassword, pin, context) ?: "")
                    put("url", e.url)
                    put("notes", e.notes)
                    put("category", e.category)
                    put("customCategory", e.customCategory)
                    put("isFavorite", e.isFavorite)
                })
            }
            inner.put("entries", entriesArr)
            val totpArr = JSONArray()
            for (a in totpDao.getAllList()) {
                totpArr.put(JSONObject().apply {
                    put("issuer", a.issuer)
                    put("accountName", a.accountName)
                    put("secret", TotpSecretCrypto.decryptSecret(a.encryptedSecret))
                    put("algorithm", a.algorithm)
                    put("digits", a.digits)
                    put("period", a.period)
                    put("iconColor", a.iconColor)
                    put("position", a.position)
                })
            }
            inner.put("totp", totpArr)
            rootObj.put("vault_encrypted", VaultCrypto.encryptBackupPayload(inner.toString(), pin))
        }

        // BAK-R01: 7. tool_state prefs + histórico de ferramentas
        if (includeToolState) {
            rootObj.put("tool_state", ToolStateStore.exportAll(context))
        }
        if (includeHistory) {
            val histArray = JSONArray()
            for (h in historyDao.getAllLogs().first()) {
                histArray.put(JSONObject().apply {
                    put("toolName", h.toolName)
                    put("resultSummary", h.resultSummary)
                    put("timestamp", h.timestamp)
                })
            }
            rootObj.put("history_logs", histArray)
        }

        return rootObj.toString(4) // Formatted JSON indentation
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    val dataJson = generateBackupJsonString()
                    context.contentResolver.openOutputStream(uri)?.use { outStream ->
                        outStream.write(dataJson.toByteArray())
                    }
                    historyDao.insertLog(HistoryLog(toolName = "BACKUP_PAYLOAD", resultSummary = dataJson, timestamp = System.currentTimeMillis()))
                    Toast.makeText(context, Res.get(R.string.backup_salvo_com_sucesso), Toast.LENGTH_LONG).show()
                    syncLogList.add(Res.get(R.string.sistema_backup_exportado_para_outro_luga))
                } catch (e: Exception) {
                    Toast.makeText(context, Res.get(R.string.erro_ao_salvar_backup_x, (e.message)), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // BAK-R04: seletor de arquivo para restaurar backup .json exportado
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    val json = context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }
                    if (!json.isNullOrBlank()) {
                        inputRestoreJson = json
                        showRestoreDialog = true
                    }
                } catch (e: Exception) {
                    Toast.makeText(context, Res.get(R.string.erro_ao_ler_arquivo_de_backup, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Apply JSON data to Local SQLite Room / Preferences databases
    suspend fun restoreBackupFromJson(jsonString: String, overwriteMode: Boolean): Boolean {
        return try {
            val root = JSONObject(jsonString)

            // 1. Kanban
            if (root.has("kanban_columns") && includeKanban) {
                if (overwriteMode) {
                    val cols = kanbanDao.getAllColumns().first()
                    for (c in cols) {
                        kanbanDao.deleteColumn(c.id)
                        kanbanDao.deleteNotesByColumn(c.id)
                    }
                }

                val colsArr = root.getJSONArray("kanban_columns")
                // Map of old column ID to new database inserted ID to retain mapping safely
                val colIdMapping = mutableMapOf<Long, Long>()

                for (i in 0 until colsArr.length()) {
                    val colObj = colsArr.getJSONObject(i)
                    val oldId = colObj.optLong("id", 0L)
                    val name = colObj.getString("name")
                    val pos = colObj.optInt("position", i)

                    val newId = kanbanDao.insertColumn(KanbanColumn(name = name, position = pos))
                    colIdMapping[oldId] = newId
                }

                if (root.has("kanban_notes")) {
                    val notesArr = root.getJSONArray("kanban_notes")
                    for (i in 0 until notesArr.length()) {
                        val noteObj = notesArr.getJSONObject(i)
                        val title = noteObj.getString("title")
                        val content = noteObj.getString("content")
                        val oldColId = noteObj.getLong("columnId")
                        val realColId = colIdMapping[oldColId] ?: colIdMapping.values.firstOrNull() ?: 1L
                        val pos = noteObj.optInt("position", 0)
                        val color = noteObj.optString("colorHex", "#FFF9C4")
                        val time = noteObj.optLong("timestamp", System.currentTimeMillis())

                        kanbanDao.insertNote(
                            KanbanNote(
                                title = title,
                                content = content,
                                columnId = realColId,
                                position = pos,
                                colorHex = color,
                                timestamp = time
                            )
                        )
                    }
                }
            }

            // 2. Alarms
            if (root.has("smart_alarms") && includeAlarms) {
                if (overwriteMode) {
                    val currentAlarms = alarmDao.getAllAlarms().first()
                    for (al in currentAlarms) {
                        alarmDao.deleteAlarm(al.id)
                    }
                }

                val alarmsArr = root.getJSONArray("smart_alarms")
                for (i in 0 until alarmsArr.length()) {
                    val alObj = alarmsArr.getJSONObject(i)
                    val hour = alObj.getInt("hour")
                    val min = alObj.getInt("minute")
                    val enabled = alObj.optBoolean("isEnabled", true)
                    val label = alObj.optString("label", "Alarme")
                    val sound = alObj.optString("soundName", Res.get(R.string.default_buzzer))
                    val gradual = alObj.optBoolean("isGradualVolume", true)
                    val snooze = alObj.optInt("snoozeMinutes", 5)
                    val maxSnooze = alObj.optInt("maxSnoozeCount", 3)

                    alarmDao.insertAlarm(
                        SmartAlarm(
                            hour = hour,
                            minute = min,
                            isEnabled = enabled,
                            label = label,
                            soundName = sound,
                            isGradualVolume = gradual,
                            snoozeMinutes = snooze,
                            maxSnoozeCount = maxSnooze
                        )
                    )
                }
            }

            // 3. Calendar backup events
            if (root.has("calendar_events") && includeCalendar) {
                val editor = calendarPrefs.edit()
                if (overwriteMode) {
                    editor.clear()
                }
                val calendarArr = root.getJSONArray("calendar_events")
                for (i in 0 until calendarArr.length()) {
                    val evObj = calendarArr.getJSONObject(i)
                    val key = evObj.getString("key")
                    val title = evObj.getString("title")
                    val desc = evObj.getString("description")
                    val dStr = evObj.getString("dateString")
                    val tStr = evObj.getString("timeString")
                    val calName = evObj.optString("calendarName", Res.get(R.string.calendario_offline))

                    val payload = "$title||$desc||$dStr||$tStr||$calName"
                    editor.putString(key, payload)
                }
                editor.apply()
            }

            // BAK-R02: 4. Shopping lists + items (remapeia listId)
            if (root.has("shopping_lists") && includeShopping) {
                if (overwriteMode) {
                    shoppingDao.getAllLists().first().forEach { shoppingDao.deleteList(it) }
                }
                val listIdMap = mutableMapOf<Long, Long>()
                val listsArr = root.getJSONArray("shopping_lists")
                for (i in 0 until listsArr.length()) {
                    val l = listsArr.getJSONObject(i)
                    val newId = shoppingDao.insertList(ShoppingList(
                        title = l.getString("title"),
                        timestamp = l.optLong("timestamp", System.currentTimeMillis())
                    ))
                    listIdMap[l.optLong("id", 0L)] = newId
                }
                if (root.has("shopping_items")) {
                    val itemsArr = root.getJSONArray("shopping_items")
                    for (i in 0 until itemsArr.length()) {
                        val it = itemsArr.getJSONObject(i)
                        shoppingDao.insertItem(ShoppingItem(
                            listId = listIdMap[it.getLong("listId")] ?: listIdMap.values.firstOrNull() ?: continue,
                            name = it.getString("name"),
                            isChecked = it.optBoolean("isChecked", false)
                        ))
                    }
                }
            }

            // BAK-R02: 5. Media playlists + items (remapeia playlistId)
            if (root.has("media_playlists") && includePlaylists) {
                if (overwriteMode) {
                    playlistDao.getAllPlaylists().first().forEach {
                        playlistDao.deleteItemsForPlaylist(it.id)
                        playlistDao.deletePlaylist(it.id)
                    }
                }
                val plIdMap = mutableMapOf<Long, Long>()
                val plArr = root.getJSONArray("media_playlists")
                for (i in 0 until plArr.length()) {
                    val p = plArr.getJSONObject(i)
                    val newId = playlistDao.insertPlaylist(MediaPlaylist(
                        name = p.getString("name"),
                        description = p.optString("description", ""),
                        timestamp = p.optLong("timestamp", System.currentTimeMillis())
                    ))
                    plIdMap[p.optLong("id", 0L)] = newId
                }
                if (root.has("playlist_items")) {
                    val itemsArr = root.getJSONArray("playlist_items")
                    for (i in 0 until itemsArr.length()) {
                        val it = itemsArr.getJSONObject(i)
                        playlistDao.insertPlaylistItem(PlaylistItem(
                            playlistId = plIdMap[it.getLong("playlistId")] ?: plIdMap.values.firstOrNull() ?: continue,
                            name = it.getString("name"),
                            path = it.getString("path"),
                            size = it.optString("size", ""),
                            type = it.optString("type", "AUDIO"),
                            isLocal = it.optBoolean("isLocal", true)
                        ))
                    }
                }
            }

            // BAK-R02: 6. OBD sessions + logs + EcoScan reports
            if (root.has("obd_sessions") && includeObd) {
                if (overwriteMode) {
                    obdDao.clearLogEntries()
                    obdDao.clearSessions()
                }
                val sessIdMap = mutableMapOf<Long, Long>()
                val sessArr = root.getJSONArray("obd_sessions")
                for (i in 0 until sessArr.length()) {
                    val s = sessArr.getJSONObject(i)
                    val newId = obdDao.insertSession(ObdSessionEntity(
                        startTimeMs = s.getLong("startTimeMs"),
                        endTimeMs = s.optLong("endTimeMs", 0L),
                        vehicleName = s.optString("vehicleName", ""),
                        maxRpm = s.optInt("maxRpm", 0),
                        maxSpeedKmh = s.optInt("maxSpeedKmh", 0),
                        distanceKm = s.optDouble("distanceKm", 0.0).toFloat(),
                        fuelConsumedL = s.optDouble("fuelConsumedL", 0.0).toFloat()
                    ))
                    sessIdMap[s.optLong("id", 0L)] = newId
                }
                if (root.has("obd_log_entries")) {
                    val logsArr = root.getJSONArray("obd_log_entries")
                    for (i in 0 until logsArr.length()) {
                        val e = logsArr.getJSONObject(i)
                        obdDao.insertLogEntry(ObdLogEntryEntity(
                            sessionId = sessIdMap[e.getLong("sessionId")] ?: continue,
                            timestampMs = e.getLong("timestampMs"),
                            rpm = e.optInt("rpm", 0),
                            speedKmh = e.optInt("speedKmh", 0),
                            engineLoadPct = e.optDouble("engineLoadPct", 0.0).toFloat(),
                            coolantTempC = e.optInt("coolantTempC", 0),
                            voltage = e.optDouble("voltage", 0.0).toFloat()
                        ))
                    }
                }
            }
            if (root.has("ecoscan_reports") && includeObd) {
                if (overwriteMode) {
                    ecoScanDao.getAllReports().first().forEach { ecoScanDao.deleteReport(it.id) }
                }
                val repArr = root.getJSONArray("ecoscan_reports")
                for (i in 0 until repArr.length()) {
                    val r = repArr.getJSONObject(i)
                    ecoScanDao.insertReport(EcoScanReportEntity(
                        timestampUtcMs = r.getLong("timestampUtcMs"),
                        profileId = r.optString("profileId", ""),
                        profileName = r.optString("profileName", ""),
                        isSimulation = r.optBoolean("isSimulation", false),
                        scenarioName = r.optString("scenarioName").ifEmpty { null },
                        preConditionCaveat = r.optString("preConditionCaveat").ifEmpty { null },
                        scoreGeral = r.optInt("scoreGeral", 0),
                        fuelTrimTotalPct = r.optDouble("fuelTrimTotalPct", 0.0).toFloat(),
                        o2FrequencyHz = r.optDouble("o2FrequencyHz", 0.0).toFloat(),
                        o2Crossings = r.optInt("o2Crossings", 0),
                        mapAvgKpa = r.optDouble("mapAvgKpa", 0.0).toFloat(),
                        ectAvgC = r.optDouble("ectAvgC", 0.0).toFloat(),
                        tpsAvgPct = r.optDouble("tpsAvgPct", 0.0).toFloat(),
                        rpmAvg = r.optDouble("rpmAvg", 0.0).toFloat(),
                        timingAvgDeg = r.optDouble("timingAvgDeg", 0.0).toFloat(),
                        batteryAvgV = r.optDouble("batteryAvgV", 0.0).toFloat(),
                        confirmedDtcsCsv = r.optString("confirmedDtcsCsv", ""),
                        pendingDtcsCsv = r.optString("pendingDtcsCsv", ""),
                        aiProvider = r.optString("aiProvider").ifEmpty { null },
                        aiAdviceText = r.optString("aiAdviceText").ifEmpty { null }
                    ))
                }
            }

            // BAK-R02/R05: cofre/TOTP — blob decifrado com o PIN do backup e
            // re-cifrado com as chaves deste device antes de persistir.
            if (root.has("vault_encrypted") && includeVault && !vaultPinForBackup.isNullOrEmpty()) {
                val pin = vaultPinForBackup!!
                val innerJson = VaultCrypto.decryptBackupPayload(root.getString("vault_encrypted"), pin)
                if (innerJson != null) {
                    val inner = JSONObject(innerJson)
                    // se o cofre ainda não existe neste device, o PIN do backup vira o novo PIN
                    if (!VaultCrypto.isVaultSetup(context)) VaultCrypto.setupPin(context, pin)
                    if (overwriteMode) {
                        vaultDao.getAll().first().forEach { vaultDao.delete(it.id) }
                        totpDao.deleteAll()
                    }
                    val entriesArr = inner.optJSONArray("entries") ?: JSONArray()
                    for (i in 0 until entriesArr.length()) {
                        val e = entriesArr.getJSONObject(i)
                        vaultDao.insert(VaultEntry(
                            title = e.getString("title"),
                            username = e.optString("username", ""),
                            encryptedPassword = VaultCrypto.encrypt(e.optString("password", ""), pin, context),
                            url = e.optString("url", ""),
                            notes = e.optString("notes", ""),
                            category = e.optString("category", "login"),
                            customCategory = e.optString("customCategory", ""),
                            isFavorite = e.optBoolean("isFavorite", false)
                        ))
                    }
                    val totpArr = inner.optJSONArray("totp") ?: JSONArray()
                    for (i in 0 until totpArr.length()) {
                        val a = totpArr.getJSONObject(i)
                        totpDao.insert(TotpAccount(
                            issuer = a.getString("issuer"),
                            accountName = a.getString("accountName"),
                            encryptedSecret = TotpSecretCrypto.encryptSecret(a.getString("secret")),
                            algorithm = a.optString("algorithm", "SHA1"),
                            digits = a.optInt("digits", 6),
                            period = a.optInt("period", 30),
                            iconColor = a.optString("iconColor", "#00D4FF"),
                            position = a.optInt("position", 0)
                        ))
                    }
                }
            }

            // BAK-R02: 7. tool_state + histórico
            if (root.has("tool_state") && includeToolState) {
                ToolStateStore.importAll(context, root.getJSONObject("tool_state"), overwriteMode)
            }
            if (root.has("history_logs") && includeHistory) {
                if (overwriteMode) historyDao.clearHistory()
                val histArr = root.getJSONArray("history_logs")
                for (i in 0 until histArr.length()) {
                    val h = histArr.getJSONObject(i)
                    historyDao.insertLog(HistoryLog(
                        toolName = h.getString("toolName"),
                        resultSummary = h.optString("resultSummary", ""),
                        timestamp = h.optLong("timestamp", System.currentTimeMillis())
                    ))
                }
            }

            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Res.get(R.string.backup_integracao_drive)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Res.get(R.string.voltar))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // Section 1: Dynamic Status configuration selector checkbox
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.FilterList, "Filtro", tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = Res.get(R.string.selecione_o_que_incluir_no_backup),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeKanban, onCheckedChange = { includeKanban = it })
                            Text(Res.get(R.string.quadro_kanban), fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeAlarms, onCheckedChange = { includeAlarms = it })
                            Text("Alarmes", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeCalendar, onCheckedChange = { includeCalendar = it })
                            Text("Agenda", fontSize = 13.sp)
                        }
                    }
                    // BAK-R01: demais seções exportáveis
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeShopping, onCheckedChange = { includeShopping = it })
                            Text(Res.get(R.string.listas_de_compras), fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includePlaylists, onCheckedChange = { includePlaylists = it })
                            Text("Playlists", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeObd, onCheckedChange = { includeObd = it })
                            Text("OBD/EcoScan", fontSize = 13.sp)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeToolState, onCheckedChange = { includeToolState = it })
                            Text(Res.get(R.string.dados_das_ferramentas), fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeHistory, onCheckedChange = { includeHistory = it })
                            Text(Res.get(R.string.historico), fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // BAK-R03: cofre só entra cifrado — opt-in explícito
                            Checkbox(checked = includeVault, onCheckedChange = { includeVault = it })
                            Text(Res.get(R.string.cofre_2fa_cifrado), fontSize = 13.sp)
                        }
                    }
                }
            }

            // Section 2: Cloud Sync — multi-provider real
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                border = androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CloudSync, "Cloud", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(Res.get(R.string.sincronizacao_em_nuvem), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        Res.get(R.string.conecte_sua_conta_em_um_ou_mais_servicos),
                        fontSize = 12.sp, color = Color.Gray
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    CloudProvider.entries.forEach { provider ->
                        val isConnected = provider in connectedProviders
                        val isSyncing = activeSyncProvider == provider
                        val lastSync = tokenStore.getLastSync(provider)
                        val lastSyncStr = if (lastSync == 0L) "Nunca" else
                            SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(lastSync))

                        Card(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isConnected)
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            border = androidx.compose.foundation.BorderStroke(
                                0.5.dp,
                                if (isConnected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(provider.iconEmoji, fontSize = 20.sp)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(provider.label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                            Text(
                                                if (isConnected) Res.get(R.string.ultimo_sync_x, lastSyncStr) else Res.get(R.string.nao_conectado),
                                                fontSize = 11.sp,
                                                color = if (isConnected) MaterialTheme.colorScheme.primary else Color.Gray
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isConnected) Color(0xFFC8E6C9) else Color(0xFFFFCDD2))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            if (isConnected) Res.get(R.string.connected).uppercase() else "OFFLINE",
                                            color = if (isConnected) Color(0xFF1B5E20) else Color(0xFFB71C1C),
                                            fontWeight = FontWeight.Bold, fontSize = 9.sp
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (!isConnected) {
                                        Button(
                                            onClick = {
                                                syncLogList.add(Res.get(R.string.auth_abrindo_login_x_no_browser, (provider.label)))
                                                CloudSyncManager.launchOAuth(context, provider, tokenStore)
                                            },
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.Login, null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Conectar", fontSize = 11.sp)
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                withVaultPinIfNeeded(includeVault) {
                                                activeSyncProvider = provider
                                                coroutineScope.launch {
                                                    val json = generateBackupJsonString()
                                                    val ok = CloudSyncManager.uploadBackup(provider, json, tokenStore) { syncLogList.add(it) }
                                                    if (ok) {
                                                        historyDao.insertLog(HistoryLog(toolName = "BACKUP_PAYLOAD", resultSummary = json, timestamp = System.currentTimeMillis()))
                                                        Toast.makeText(context, Res.get(R.string.backup_enviado_para_x, (provider.label)), Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        Toast.makeText(context, Res.get(R.string.falha_no_upload_para_x, (provider.label)), Toast.LENGTH_SHORT).show()
                                                    }
                                                    activeSyncProvider = null
                                                }
                                                }
                                            },
                                            enabled = !isSyncing,
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                        ) {
                                            if (isSyncing) {
                                                CircularProgressIndicator(modifier = Modifier.size(12.dp), color = Color.White, strokeWidth = 2.dp)
                                            } else {
                                                Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(14.dp))
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(if (isSyncing) Res.get(R.string.enviando) else Res.get(R.string.enviar), fontSize = 11.sp)
                                        }

                                        OutlinedButton(
                                            onClick = {
                                                activeSyncProvider = provider
                                                coroutineScope.launch {
                                                    val json = CloudSyncManager.downloadBackup(provider, tokenStore) { syncLogList.add(it) }
                                                    activeSyncProvider = null
                                                    if (json != null) {
                                                        inputRestoreJson = json
                                                        showRestoreDialog = true
                                                    } else {
                                                        Toast.makeText(context, Res.get(R.string.nenhum_backup_encontrado_no_x, (provider.label)), Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            enabled = !isSyncing,
                                            modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                        ) {
                                            Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Restaurar", fontSize = 11.sp)
                                        }

                                        IconButton(
                                            onClick = {
                                                tokenStore.disconnect(provider)
                                                refreshConnected()
                                                syncLogList.add(Res.get(R.string.info_x_desconectado, (provider.label)))
                                            },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(Icons.Default.LinkOff, "Desconectar", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Log console
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(Res.get(R.string.log_de_sincronizacao), fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color.Gray)
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black)
                            .border(1.dp, Color.DarkGray, RoundedCornerShape(6.dp))
                            .padding(8.dp)
                    ) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(syncLogList.toList().asReversed()) { logLine ->
                                Text(
                                    text = logLine,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = when {
                                        logLine.contains("[OK]") || logLine.contains("sucesso") || logLine.contains("success") -> Color(0xFF66BB6A)
                                        logLine.contains("[ERRO]") -> Color(0xFFEF5350)
                                        logLine.contains("[AUTH]") -> Color(0xFFFFD54F)
                                        logLine.contains("[INFO]") -> Color(0xFF4FC3F7)
                                        else -> Color.White
                                    },
                                    modifier = Modifier.padding(bottom = 2.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        Res.get(R.string.i_para_usar_registre_um_app_nas_consoles),
                        fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // Section 3: Offline Physical Files / Local Area
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Save, Res.get(R.string.salvar_local), tint = MaterialTheme.colorScheme.secondary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = Res.get(R.string.backup_local_manual_exportar_importar),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = Res.get(R.string.exporte_as_colecoes_diretamente_para_seu),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Generate Backup action button
                        Button(
                            onClick = {
                                withVaultPinIfNeeded(includeVault) {
                                coroutineScope.launch {
                                    val dataJson = generateBackupJsonString()
                                    backupJsonPreview = dataJson
                                         
                                    // Save physical file backup configuration to downloads
                                    try {
                                        val state = Environment.getExternalStorageState()
                                        val baseFolder = if (Environment.MEDIA_MOUNTED == state) {
                                            context.getExternalFilesDir(null)
                                        } else {
                                            context.filesDir
                                        }
                                        val file = File(baseFolder, "canivete_suico_backup.json")
                                        val out = FileOutputStream(file)
                                        out.write(dataJson.toByteArray())
                                        out.close()
                                        currentBackupLocalPath = file.absolutePath
                                        
                                        historyDao.insertLog(HistoryLog(id = 0, toolName = "BACKUP_PAYLOAD", resultSummary = dataJson, timestamp = System.currentTimeMillis()))
                                        syncLogList.add(Res.get(R.string.sistema_arquivo_fisico_gerado_em_x, (file.name)))
                                        Toast.makeText(context, Res.get(R.string.backup_json_criado_e_copiado), Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        Toast.makeText(context, Res.get(R.string.armazenado_na_area_de_transferencia), Toast.LENGTH_SHORT).show()
                                    }
                                    
                                    // Copy to clipboard
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = ClipData.newPlainText(Res.get(R.string.backup_canivete_suico), dataJson)
                                    clipboard.setPrimaryClip(clip)
                                }
                                }
                            },
                            modifier = Modifier.weight(1.2f),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                        ) {
                            Icon(Icons.Default.Code, "JSON", modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(Res.get(R.string.exportar_json), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // Save As / Download Button
                        Button(
                            onClick = {
                                withVaultPinIfNeeded(includeVault) {
                                    val fileName = "canivete_suico_backup_${System.currentTimeMillis() / 1000}.json"
                                    createDocumentLauncher.launch(fileName)
                                }
                            },
                            modifier = Modifier.weight(1.2f),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary)
                        ) {
                            Icon(Icons.Default.Download, "Download", modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(Res.get(R.string.salvar_como), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // Open Import dialog action button
                        OutlinedButton(
                            onClick = {
                                inputRestoreJson = ""
                                showRestoreDialog = true
                            },
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Icon(Icons.Default.Input, Res.get(R.string.importar_json), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(Res.get(R.string.importar_json), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // BAK-R04: restaurar a partir de arquivo .json no armazenamento
                        OutlinedButton(
                            onClick = { openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Icon(Icons.Default.FolderOpen, Res.get(R.string.abrir_arquivo), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(Res.get(R.string.abrir_arquivo), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (backupJsonPreview.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(Res.get(R.string.visualizacao_do_json_exportado), fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .border(0.5.dp, Color.Gray, RoundedCornerShape(6.dp))
                                .padding(8.dp)
                        ) {
                            Text(
                                text = backupJsonPreview,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        }
                        if (currentBackupLocalPath.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                Res.get(R.string.fisicamente_salvo_em_x, currentBackupLocalPath),
                                fontSize = 9.sp,
                                color = Color.Gray,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Backup Recording History section
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.History, Res.get(R.string.historico), tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = Res.get(R.string.historico_de_gravacoes_x, (filteredBackups.size)),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = Res.get(R.string.lista_de_backups_salvos_automaticamente),
                        fontSize = 11.sp,
                        color = Color.Gray
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    if (filteredBackups.isEmpty()) {
                        Text(
                            Res.get(R.string.nenhum_historico_gravado_ainda_crie_um_b),
                            fontSize = 12.sp,
                            color = Color.LightGray,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                        )
                    } else {
                        // Display list of local backup logs
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            filteredBackups.forEach { entry ->
                                val dateStr = remember(entry.timestamp) {
                                    val sdf = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.getDefault())
                                    sdf.format(java.util.Date(entry.timestamp))
                                }
                                val payloadSize = remember(entry.resultSummary) {
                                    entry.resultSummary.toByteArray().size
                                }
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = Res.get(R.string.backup_x, dateStr),
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = Res.get(R.string.x_bytes_de_dados, payloadSize),
                                                fontSize = 11.sp,
                                                color = Color.Gray
                                            )
                                        }

                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(
                                                onClick = {
                                                    coroutineScope.launch {
                                                        historyDao.deleteLog(entry)
                                                    }
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = Res.get(R.string.excluir_registro),
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }

                                            Button(
                                                onClick = {
                                                    inputRestoreJson = entry.resultSummary
                                                    showRestoreDialog = true
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Restore,
                                                    contentDescription = "Restaurar",
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Restaurar", fontSize = 10.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    // Modal dialogue to import JSON backup configuration details with clear merge strategy
    if (showRestoreDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = { Text(Res.get(R.string.restaurar_configuracoes)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 350.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        Res.get(R.string.cole_o_texto_json_do_backup_ou_revise_a),
                        fontSize = 12.sp,
                        color = Color.DarkGray
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    
                    OutlinedTextField(
                        value = inputRestoreJson,
                        onValueChange = { inputRestoreJson = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        label = { Text(Res.get(R.string.conteudo_json_do_backup)) },
                        placeholder = { Text(Res.get(R.string.cole_o_json_do_backup_aqui)) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        Res.get(R.string.estrategia_de_importacao),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Text(
                        Res.get(R.string.mesclar_junta_os_itens_da_copia_com_os_d),
                        fontSize = 11.sp,
                        color = Color.Gray
                    )
                }
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Strategy 1: Merge
                    TextButton(
                        onClick = {
                            if (inputRestoreJson.trim().isNotEmpty()) {
                                withVaultPinIfNeeded(includeVault && inputRestoreJson.contains("vault_encrypted")) {
                                coroutineScope.launch {
                                    val fine = restoreBackupFromJson(inputRestoreJson, overwriteMode = false)
                                    if (fine) {
                                        Toast.makeText(context, Res.get(R.string.dados_integrados_com_sucesso_mesclado), Toast.LENGTH_LONG).show()
                                        showRestoreDialog = false
                                        syncLogList.add(Res.get(R.string.sistema_importacao_concluida_com_estrate))
                                    } else {
                                        Toast.makeText(context, Res.get(R.string.erro_ao_analisar_o_json_do_backup_verifi), Toast.LENGTH_LONG).show()
                                    }
                                }
                                }
                            }
                        }
                    ) {
                        Text("MESCLAR", fontWeight = FontWeight.Bold)
                    }

                    // Strategy 2: Overwrite
                    Button(
                        onClick = {
                            if (inputRestoreJson.trim().isNotEmpty()) {
                                withVaultPinIfNeeded(includeVault && inputRestoreJson.contains("vault_encrypted")) {
                                coroutineScope.launch {
                                    val fine = restoreBackupFromJson(inputRestoreJson, overwriteMode = true)
                                    if (fine) {
                                        Toast.makeText(context, Res.get(R.string.bancos_limpos_e_sobrescritos_com_sucesso), Toast.LENGTH_LONG).show()
                                        showRestoreDialog = false
                                        syncLogList.add(Res.get(R.string.sistema_importacao_concluida_com_estrate_2))
                                    } else {
                                        Toast.makeText(context, Res.get(R.string.erro_ao_analisar_o_json_do_backup_verifi_2), Toast.LENGTH_LONG).show()
                                    }
                                }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("SOBRESCREVER", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) {
                    Text(Res.get(R.string.cancelar))
                }
            }
        )
    }

    // BAK-R05: diálogo de PIN do cofre — exigido para exportar/restaurar o blob vault_encrypted
    if (showVaultPinDialog) {
        AlertDialog(
            onDismissRequest = { showVaultPinDialog = false; pendingVaultAction = null },
            title = { Text(Res.get(R.string.pin_do_cofre), fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(Res.get(R.string.pin_cofre_necessario_para_incluir_segredos), fontSize = 12.sp, color = Color.Gray)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = vaultPinInput,
                        onValueChange = { vaultPinInput = it },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        label = { Text(Res.get(R.string.pin_do_cofre)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (VaultCrypto.verifyPin(context, vaultPinInput)) {
                            vaultPinForBackup = vaultPinInput
                            showVaultPinDialog = false
                            val action = pendingVaultAction
                            pendingVaultAction = null
                            action?.invoke()
                        } else {
                            Toast.makeText(context, Res.get(R.string.pin_incorreto), Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text(Res.get(R.string.confirmar)) }
            },
            dismissButton = {
                TextButton(onClick = { showVaultPinDialog = false; pendingVaultAction = null }) {
                    Text(Res.get(R.string.cancelar))
                }
            }
        )
    }
}
}
