package com.aegis.bastion.console

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.aegis.bastion.AegisApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class IpaUser(
    val uid: String,
    val first: String = "",
    val last: String = "",
    val email: String = "",
    val disabled: Boolean = false,
    val failedLogins: Int = 0,
    val groups: List<String> = emptyList(),
    val passwordExpires: String? = null,
)

/** A pending change, shown in a confirm dialog before it runs. */
sealed interface IpaAction {
    val uid: String

    data class Create(override val uid: String, val first: String, val last: String, val email: String,
                      val group: String) : IpaAction
    data class Disable(override val uid: String) : IpaAction
    data class Enable(override val uid: String) : IpaAction
    data class ResetPassword(override val uid: String) : IpaAction
    data class ClearLockout(override val uid: String) : IpaAction

    val label: String
        get() = when (this) {
            is Create -> "Create user $uid"
            is Disable -> "Disable $uid"
            is Enable -> "Enable $uid"
            is ResetPassword -> "Reset password of $uid"
            is ClearLockout -> "Clear login lockout of $uid"
        }
}

/**
 * `ipa` commands over SSH on mgmt01 as the Console user. Each run gets its own
 * Kerberos ticket cache: the admin password arrives on stdin (never on a command
 * line), kinit reads it, and the cache is destroyed when the command ends.
 */
object IpaScript {
    val UID = Regex("^[a-z_][a-z0-9_.-]{0,31}$")
    val PRINCIPAL = Regex("^[A-Za-z0-9_.-]{1,64}(@[A-Z0-9.-]{1,64})?$")
    private val NAME = Regex("^[\\p{L}][\\p{L} .'-]{0,63}$")
    private val EMAIL = Regex("^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}$")
    val GROUP = Regex("^[a-z_][a-z0-9_.-]{0,63}$")

    const val GROUPS_MARKER = "@@AEGIS_GROUPS@@"

    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    fun validateCreate(a: IpaAction.Create): Map<String, String> = buildMap {
        if (!UID.matches(a.uid)) put("uid", "lowercase letters, digits, . _ - (max 32)")
        if (!NAME.matches(a.first)) put("first", "a first name")
        if (!NAME.matches(a.last)) put("last", "a last name")
        if (a.email.isNotBlank() && !EMAIL.matches(a.email)) put("email", "an email address")
        if (a.group.isNotBlank() && !GROUP.matches(a.group)) put("group", "a group name, e.g. hpc-researchers")
    }

    fun body(a: IpaAction?): String = when (a) {
        null -> "ipa user-find --all --raw --sizelimit=0 && echo $GROUPS_MARKER && " +
            "ipa group-find --pkey-only --raw --sizelimit=0"
        is IpaAction.Create -> buildString {
            append("ipa user-add ${q(a.uid)} --first=${q(a.first)} --last=${q(a.last)} --random")
            if (a.email.isNotBlank()) append(" --email=${q(a.email)}")
            if (a.group.isNotBlank()) append(" && ipa group-add-member ${q(a.group)} --users=${q(a.uid)}")
        }
        is IpaAction.Disable -> "ipa user-disable ${q(a.uid)}"
        is IpaAction.Enable -> "ipa user-enable ${q(a.uid)}"
        is IpaAction.ResetPassword -> "ipa user-mod ${q(a.uid)} --random"
        is IpaAction.ClearLockout -> "ipa user-unlock ${q(a.uid)}"
    }

    /** Full shell script; run as `bash -c <script>` with the password as the first stdin line. */
    fun script(principal: String, action: IpaAction?): String = """
        export KRB5CCNAME="FILE:${'$'}(mktemp /tmp/aegis-ipa.XXXXXX)"
        trap 'kdestroy -q 2>/dev/null; rm -f "${'$'}{KRB5CCNAME#FILE:}"' EXIT
        IFS= read -r AEGIS_PW || true
        if ! printf '%s\n' "${'$'}AEGIS_PW" | kinit ${q(principal)} >/dev/null 2>&1; then
            unset AEGIS_PW; echo "AEGIS_RC=kinit"; exit 0
        fi
        unset AEGIS_PW
        ${body(action)}
        echo "AEGIS_RC=${'$'}?"
    """.trimIndent()

    /**
     * Groups from the part after [GROUPS_MARKER] (`ipa group-find --pkey-only --raw`).
     * ipausers is left out: every user is in it already.
     */
    fun parseGroups(out: String): List<String> =
        out.substringAfter(GROUPS_MARKER, "").lines()
            .map { it.trim() }
            .filter { it.startsWith("cn:", ignoreCase = true) }
            .map { it.substringAfter(':').trim() }
            .filter { it.isNotEmpty() && it != "ipausers" }
            .distinct()
            .sorted()

    /** Parses `ipa user-find --all --raw`: blocks of "  key: value", one per user. */
    fun parseUsers(all: String): List<IpaUser> {
        val out = all.substringBefore(GROUPS_MARKER)
        val users = mutableListOf<IpaUser>()
        var cur: MutableMap<String, MutableList<String>>? = null
        fun flush() {
            val c = cur ?: return
            val uid = c["uid"]?.firstOrNull() ?: return
            users += IpaUser(
                uid = uid,
                first = c["givenname"]?.firstOrNull().orEmpty(),
                last = c["sn"]?.firstOrNull().orEmpty(),
                email = c["mail"]?.firstOrNull().orEmpty(),
                disabled = c["nsaccountlock"]?.firstOrNull()?.equals("TRUE", ignoreCase = true) == true,
                failedLogins = c["krbloginfailedcount"]?.firstOrNull()?.toIntOrNull() ?: 0,
                groups = c["memberof"].orEmpty()
                    .filter { ",cn=groups," in it }
                    .map { it.substringAfter("cn=").substringBefore(",") }
                    .sorted(),
                passwordExpires = c["krbpasswordexpiration"]?.firstOrNull()?.let(::ldapTime),
            )
        }
        for (line in out.lines()) {
            val t = line.trim()
            val key = t.substringBefore(':', "").lowercase()
            if (key.isEmpty() || t.startsWith("-") || t.startsWith("AEGIS_RC=")) continue
            val value = t.substringAfter(':').trim()
            if (key == "dn") {
                flush()
                cur = mutableMapOf()
            }
            cur?.getOrPut(key) { mutableListOf() }?.add(value)
        }
        flush()
        return users.sortedBy { it.uid }
    }

    /** "20270320103000Z" -> "2027-03-20". */
    private fun ldapTime(v: String): String? =
        if (v.length >= 8 && v.take(8).all { it.isDigit() }) "${v.take(4)}-${v.substring(4, 6)}-${v.substring(6, 8)}" else null

    fun randomPassword(out: String): String? =
        Regex("Random password:\\s*(\\S+)").find(out)?.groupValues?.get(1)
}

data class UsersUiState(
    val principal: String = "admin",
    val users: List<IpaUser>? = null,
    /** FreeIPA groups for the Create dialog, loaded with the user list. */
    val groups: List<String> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    /** A one-time password to hand to the user; shown once. */
    val issuedPassword: Pair<String, String>? = null,
    /** Non-null while the admin password dialog is open. */
    val passwordNeededFor: String? = null,
    val filter: String = "",
)

class UsersViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("aegis_ipa", Context.MODE_PRIVATE)
    private val runner = SshRunner(app)

    private val _state = MutableStateFlow(UsersUiState(principal = prefs.getString("principal", "admin") ?: "admin"))
    val state: StateFlow<UsersUiState> = _state.asStateFlow()

    // Admin password: memory only, forgotten after 5 minutes or when the screen's ViewModel dies.
    private var adminPassword: String? = null
    private var passwordAt = 0L
    private var waiting: IpaAction? = null
    private var waitingList = false

    private fun cachedPassword(): String? =
        adminPassword?.takeIf { SystemClock.elapsedRealtime() - passwordAt < 5 * 60_000 }
            ?: run { adminPassword = null; null }

    fun setPrincipal(p: String) {
        _state.update { it.copy(principal = p.trim()) }
        prefs.edit().putString("principal", p.trim()).apply()
        adminPassword = null
    }

    fun setFilter(f: String) = _state.update { it.copy(filter = f) }

    fun refresh() = execute(null)

    fun perform(action: IpaAction) = execute(action)

    fun dismissIssued() = _state.update { it.copy(issuedPassword = null) }

    fun forgetPassword() { adminPassword = null }

    fun answerPassword(password: String?) {
        _state.update { it.copy(passwordNeededFor = null) }
        if (password.isNullOrEmpty()) {
            waiting = null; waitingList = false
            _state.update { it.copy(loading = false) }
            return
        }
        adminPassword = password
        passwordAt = SystemClock.elapsedRealtime()
        val next = waiting
        val list = waitingList
        waiting = null; waitingList = false
        if (list) execute(null) else if (next != null) execute(next)
    }

    private fun execute(action: IpaAction?) {
        val principal = _state.value.principal
        if (!IpaScript.PRINCIPAL.matches(principal)) {
            _state.update { it.copy(error = "Admin principal looks wrong: $principal") }
            return
        }
        val pw = cachedPassword()
        if (pw == null) {
            waiting = action; waitingList = action == null
            _state.update { it.copy(passwordNeededFor = action?.label ?: "List users") }
            return
        }
        _state.update { it.copy(loading = true, error = null, message = if (action == null) it.message else null) }
        viewModelScope.launch {
            val r = runner.run(
                "bash -c " + IpaScript.q(IpaScript.script(principal, action)),
                (pw + "\n").toByteArray(Charsets.UTF_8),
                timeoutMs = 60_000,
            )
            val out = r.stdout
            val rc = Regex("AEGIS_RC=(\\S+)").findAll(out).lastOrNull()?.groupValues?.get(1)
            when {
                !r.ok -> _state.update { it.copy(loading = false, error = r.error) }
                rc == "kinit" -> {
                    adminPassword = null
                    _state.update { it.copy(loading = false, error = "Kerberos sign-in failed for $principal - wrong password?") }
                }
                rc != "0" -> _state.update {
                    it.copy(loading = false, error = (r.stderr.lines() + out.lines())
                        .firstOrNull { l -> "ERROR" in l }?.trim() ?: "ipa failed (${rc ?: "no exit code"})")
                }
                action == null -> _state.update {
                    it.copy(loading = false, users = IpaScript.parseUsers(out), groups = IpaScript.parseGroups(out))
                }
                else -> {
                    val issued = IpaScript.randomPassword(out)?.let { action.uid to it }
                    _state.update { it.copy(loading = false, message = "${action.label}: done", issuedPassword = issued) }
                    execute(null)   // show the new state
                }
            }
        }
    }

    override fun onCleared() {
        adminPassword = null
        super.onCleared()
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { UsersViewModel(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as AegisApp) }
        }
    }
}
