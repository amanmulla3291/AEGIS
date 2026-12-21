package com.aegis.bastion.console

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Which kind of session a saved command makes sense in. */
enum class SnippetScope { LINUX, SWITCH }

/** A saved command: tapping it types [command] + Enter into the open session. */
@Serializable
data class Snippet(
    val id: String,
    val label: String,
    val command: String,
    val scope: SnippetScope = SnippetScope.LINUX,
)

/** Saved commands in SharedPreferences as JSON; first use gets a starter set. */
class SnippetStore(context: Context) {

    private val prefs = context.getSharedPreferences("aegis_snippets", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<Snippet> {
        val raw = prefs.getString(KEY, null) ?: return DEFAULTS
        return runCatching { json.decodeFromString<List<Snippet>>(raw) }.getOrDefault(DEFAULTS)
    }

    fun save(list: List<Snippet>) {
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    companion object {
        private const val KEY = "snippets_v1"

        val DEFAULTS = listOf(
            Snippet("d-sinfo", "nodes", "sinfo -N -l"),
            Snippet("d-squeue", "queue", "squeue -l"),
            Snippet("d-sacct", "jobs today", "sacct -X -S today --format=JobID,JobName%20,User,State,Elapsed,NodeList"),
            Snippet("d-df", "disk", "df -h -x tmpfs -x devtmpfs"),
            Snippet("d-free", "memory", "free -h"),
            Snippet("d-top", "htop", "htop"),
            Snippet("d-slurmctld", "slurmctld log", "sudo journalctl -u slurmctld -n 50 --no-pager"),
            Snippet("d-failed", "failed units", "systemctl --failed --no-pager"),
            Snippet("s-vlan", "vlans", "show vlan", SnippetScope.SWITCH),
            Snippet("s-ports", "port status", "show interfaces status", SnippetScope.SWITCH),
            Snippet("s-log", "log", "show logging", SnippetScope.SWITCH),
            Snippet("s-snmp", "snmp", "show snmp community", SnippetScope.SWITCH),
        )
    }
}
