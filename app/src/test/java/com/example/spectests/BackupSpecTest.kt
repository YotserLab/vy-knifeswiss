package com.example.spectests

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSpecTest {

    private val screen = "com/example/ui/screens/files/BackupSyncScreen.kt"

    // BAK-R01: backup exporta JSON único com todas as tabelas + tool_state
    @Test
    fun test_BAK_R01_full_export_sections() {
        val s = src(screen)
        listOf(
            "kanban_columns", "smart_alarms", "calendar_events",
            "shopping_lists", "shopping_items", "media_playlists", "playlist_items",
            "obd_sessions", "obd_log_entries", "ecoscan_reports",
            "tool_state", "history_logs"
        ).forEach { key ->
            assertTrue("seção $key ausente no export", s.contains("\"$key\""))
        }
        assertTrue(s.contains("ToolStateStore.exportAll"))
    }

    // BAK-R02: restore reinsere registros via DAOs remapeando IDs
    @Test
    fun test_BAK_R02_restore_reinserts_via_daos() {
        val s = src(screen)
        assertTrue(s.contains("shoppingDao.insertList") && s.contains("shoppingDao.insertItem"))
        assertTrue(s.contains("playlistDao.insertPlaylist") && s.contains("playlistDao.insertPlaylistItem"))
        assertTrue(s.contains("obdDao.insertSession") && s.contains("obdDao.insertLogEntry"))
        assertTrue(s.contains("ecoScanDao.insertReport"))
        assertTrue(s.contains("ToolStateStore.importAll"))
        // remapeamento de FKs
        assertTrue(s.contains("listIdMap") && s.contains("plIdMap") && s.contains("sessIdMap"))
    }

    // BAK-R03: cofre/TOTP ficam fora do backup em claro
    @Test
    fun test_BAK_R03_vault_totp_excluded() {
        val s = src(screen)
        assertFalse("vaultDao no backup", s.contains("vaultDao"))
        assertFalse("totpDao no backup", s.contains("totpDao"))
        assertFalse(s.contains("encryptedPassword") && s.contains("rootObj"))
        assertFalse(s.contains("encryptedSecret") && s.contains("rootObj"))
    }

    // BAK-R04: restore é ação explícita via seletor de arquivo; modo merge/sobrescrever
    @Test
    fun test_BAK_R04_explicit_restore_modes() {
        val s = src(screen)
        assertTrue(s.contains("OpenDocument") || s.contains("GetContent"))
        assertTrue(s.contains("overwriteMode = false") && s.contains("overwriteMode = true"))
    }
}
