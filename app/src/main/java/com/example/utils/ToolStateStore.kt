package com.example.utils

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistência de estado de ferramentas (pilha de calculadora, buffers,
 * seleções) em SharedPreferences "tool_state" com timestamp por entrada.
 *
 * Retenção configurável em Configurações via [setRetentionDays]:
 * 0 = para sempre; N > 0 = entradas mais antigas que N dias são removidas
 * no acesso (lazy purge — PROD-R14).
 *
 * O arquivo tool_state.xml NÃO consta nas exclusões de backup_rules /
 * data_extraction_rules, então entra no Auto Backup do Android e sobrevive
 * a reinstalação quando o backup do dispositivo está ativo (PROD-R15).
 */
object ToolStateStore {

    private const val PREFS = "tool_state"
    private const val TS_SUFFIX = "__ts"
    private const val KEY_RETENTION_DAYS = "retention_days"
    private const val KEY_PREFIX = "state_"

    /** PROD-R14: retenção em dias; 0 = manter para sempre. */
    fun getRetentionDays(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_RETENTION_DAYS, 0)

    fun setRetentionDays(context: Context, days: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_RETENTION_DAYS, days.coerceAtLeast(0)).apply()
    }

    /** PROD-R14: remove entradas mais antigas que a retenção configurada. */
    fun purgeExpired(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val days = prefs.getInt(KEY_RETENTION_DAYS, 0)
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        val stale = prefs.all.entries
            .filter { it.key.startsWith(KEY_PREFIX) && !it.key.endsWith(TS_SUFFIX) }
            .filter { prefs.getLong(it.key + TS_SUFFIX, 0L) < cutoff }
            .map { it.key }
        if (stale.isEmpty()) return
        prefs.edit().apply {
            stale.forEach { remove(it); remove(it + TS_SUFFIX) }
            apply()
        }
    }

    /** PROD-R15: limpa todos os estados salvos das ferramentas. */
    fun clearAll(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stateKeys = prefs.all.keys.filter { it.startsWith(KEY_PREFIX) }
        prefs.edit().apply {
            stateKeys.forEach { remove(it) }
            apply()
        }
    }

    fun putString(context: Context, tool: String, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PREFIX + tool, value)
            .putLong(KEY_PREFIX + tool + TS_SUFFIX, System.currentTimeMillis())
            .apply()
    }

    fun getString(context: Context, tool: String): String? {
        purgeExpired(context)
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PREFIX + tool, null)
    }

    // ── Backup (BAK-R01/BAK-R02) ─────────────────────────────────────────

    /** BAK-R01: exporta todas as entradas (estados + retenção) para JSON. */
    fun exportAll(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = JSONObject()
        prefs.all.forEach { (k, v) ->
            when (v) {
                is String -> obj.put(k, v)
                is Int -> obj.put(k, v)
                is Long -> obj.put(k, v)
                is Boolean -> obj.put(k, v)
                is Float -> obj.put(k, v.toDouble())
            }
        }
        return obj
    }

    /** BAK-R02: importa entradas de backup; `overwrite` limpa estados atuais antes. */
    fun importAll(context: Context, obj: JSONObject, overwrite: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (overwrite) {
            prefs.all.keys.filter { it.startsWith(KEY_PREFIX) }.forEach { editor.remove(it) }
        }
        for (k in obj.keys().asSequence().toList()) {
            when (val v = obj.get(k)) {
                is String -> editor.putString(k, v)
                is Int -> editor.putInt(k, v)
                is Long -> editor.putLong(k, v)
                is Boolean -> editor.putBoolean(k, v)
                is Double -> editor.putFloat(k, v.toFloat())
            }
        }
        editor.apply()
    }

    // ── HP-48G (PROD-R13) ────────────────────────────────────────────────

    private const val TOOL_HP48G = "hp48g"

    /** Estado serializado: pilha (JSONArray de doubles), buffer e precisão. */
    data class Hp48gState(val stack: List<Double>, val inputBuffer: String, val precision: Int)

    fun saveHp48g(context: Context, state: Hp48gState) {
        val stackJson = JSONArray()
        state.stack.forEach { stackJson.put(it) }
        val json = JSONObject()
            .put("stack", stackJson)
            .put("buffer", state.inputBuffer)
            .put("precision", state.precision)
        putString(context, TOOL_HP48G, json.toString())
    }

    fun loadHp48g(context: Context): Hp48gState? {
        val raw = getString(context, TOOL_HP48G) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val arr = obj.getJSONArray("stack")
            Hp48gState(
                stack = (0 until arr.length()).map { arr.getDouble(it) },
                inputBuffer = obj.optString("buffer", ""),
                precision = obj.optInt("precision", 0)
            )
        }.getOrNull()
    }
}
