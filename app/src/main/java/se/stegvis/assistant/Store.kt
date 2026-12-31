package se.stegvis.assistant

import android.content.Context
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("private", Context.MODE_PRIVATE)
    private val protected = context.assets.open("protected-packages.txt").bufferedReader().useLines {
        it.map(String::trim).filter { line -> line.isNotEmpty() && !line.startsWith("#") }.toSet()
    }

    var access: Access
        get() = Access(
            if (prefs.getBoolean("free", false)) Mode.FREE else Mode.SELECTED,
            prefs.getStringSet("selected", null).orEmpty(), prefs.getStringSet("blocked", null).orEmpty()
        )
        set(value) {
            prefs.edit().putBoolean("free", value.mode == Mode.FREE)
                .putStringSet("selected", value.selected).putStringSet("blocked", value.blocked).apply()
        }

    fun policy(): Policy {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0).map {
            InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString().trim().take(80))
        }.filter { it.id != SELF && it.name.isNotBlank() }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
        return Policy(apps, protected, access)
    }

    var provider: Provider
        get() = Provider.entries.find { it.name == prefs.getString("provider", "") } ?: Provider.OPENAI
        set(value) { prefs.edit().putString("provider", value.name).apply() }

    fun model(p: Provider) = prefs.getString("model.$p", null) ?: p.defaultModel
    fun hasKey(p: Provider) = prefs.contains("key.$p")
    fun forget(p: Provider) { prefs.edit().remove("key.$p").apply() }

    private fun masterKey(): SecretKey {
        val alias = "stegvis.provider.keys"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
    }

    var usePlan: Boolean
        get() = prefs.getBoolean("plan", !prefs.contains("provider"))
        set(value) { prefs.edit().putBoolean("plan", value).apply() }

    val hostId: String
        get() = prefs.getString("chatgpt.host", null) ?: "urn:uuid:${java.util.UUID.randomUUID()}".also {
            check(prefs.edit().putString("chatgpt.host", it).commit())
        }
    var welcomed: Boolean
        get() = prefs.getBoolean("chatgpt.welcome", false)
        set(value) { prefs.edit().putBoolean("chatgpt.welcome", value).apply() }

    fun save(p: Provider, model: String, key: String) {
        val edit = prefs.edit().putString("model.$p", model.trim().ifBlank { p.defaultModel })
        if (key.isNotBlank()) edit.putString("key.$p", seal(p.name, key.trim()))
        edit.putString("provider", p.name).putBoolean("plan", false).apply()
    }

    private fun seal(name: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        cipher.updateAAD(name.toByteArray())
        val data = cipher.iv + cipher.doFinal(value.toByteArray())
        return Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun unseal(name: String, value: String): String {
        val data = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(name.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12))
    }

    var accounts: Accounts
        get() = prefs.getString("chatgpt.accounts", null)?.let {
            Accounts.from(unseal("chatgpt.accounts", it))
        } ?: Accounts()
        set(value) {
            check(prefs.edit().putString("chatgpt.accounts", seal("chatgpt.accounts", value.encode())).commit())
        }

    fun ai(): AiProvider {
        if (usePlan) {
            val account = accounts.active?.takeIf { it.ready } ?: throw Handoff("Anslut ChatGPT i Inställningar.")
            return PlanAi(this, account.id, account.model)
        }
        val p = provider
        val value = prefs.getString("key.$p", null) ?: throw Handoff("Lägg till din API-nyckel först.")
        return CloudAi(p, model(p), unseal(p.name, value))
    }

    var log: List<String>
        get() = prefs.getString("events", "").orEmpty().lines().filter(String::isNotBlank)
        set(value) { prefs.edit().putString("events", value.take(60).joinToString("\n")).apply() }
    fun record(event: String) {
        val stamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        log = listOf("$stamp   $event") + log
    }
}
