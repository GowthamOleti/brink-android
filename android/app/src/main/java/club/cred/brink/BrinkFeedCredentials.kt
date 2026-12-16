package club.cred.brink

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The feed answered 401: it needs the username and password the publisher gave the listener. */
internal class BrinkFeedAuthRequired(val feedUrl: String) : Exception("Feed requires a password")

/**
 * Usernames and passwords for password-protected feeds (HTTP Basic), the Android side of iOS
 * `BrinkFeedCredentialStore`. Each is sealed with a non-exportable Android Keystore key, so a copied preferences
 * file or a cloud restore on another phone cannot read it; there the feed asks for the password again.
 *
 * A credential belongs to one feed URL. It is sent to that feed and to requests on the same host (redirects within the
 * host, and episode media the publisher serves from it), and never to any other host.
 */
internal object BrinkFeedCredentials {
    private const val PREFS = "brink-feed-credentials"
    private const val KEY_ALIAS = "brink-feed-credentials-v1"
    private const val MAX_FIELD = 512

    data class Credential(val username: String, val password: String)

    @Volatile private var byHost: Map<String, List<Pair<String, Credential>>>? = null
    private val lock = Any()

    fun key(feedUrl: String): String? = runCatching {
        val uri = URI(feedUrl.trim())
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        val port = if (uri.port == 443 || uri.port == 80) -1 else uri.port
        URI("https", null, host, port, uri.path.orEmpty().ifEmpty { "/" }, uri.query, null).toASCIIString()
    }.getOrNull()

    private fun host(url: String): String? = runCatching { URI(url.trim()).host?.lowercase(Locale.ROOT)?.trimEnd('.') }.getOrNull()

    fun has(context: Context, feedUrl: String): Boolean = credential(context, feedUrl) != null

    /** The credential saved for exactly this feed. */
    fun credential(context: Context, feedUrl: String): Credential? {
        val key = key(feedUrl) ?: return null
        val host = host(key) ?: return null
        return load(context)[host]?.firstOrNull { it.first == key }?.second
    }

    /** `Authorization` header value for a request to [url], from a feed credential on the same host. */
    fun authorization(context: Context, url: String): String? {
        val host = host(url) ?: return null
        val rows = load(context)[host] ?: return null
        if (!url.trim().startsWith("https://", ignoreCase = true)) return null
        val key = key(url)
        val credential = rows.firstOrNull { it.first == key }?.second ?: rows.first().second
        return basic(credential)
    }

    fun basic(credential: Credential): String = "Basic " + Base64.encodeToString(
        "${credential.username}:${credential.password}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    fun save(context: Context, feedUrl: String, credential: Credential) {
        val key = requireNotNull(key(feedUrl))
        require(credential.username.length <= MAX_FIELD && credential.password.length <= MAX_FIELD)
        val sealed = seal(JSONObject().put("u", credential.username).put("p", credential.password).toString())
        synchronized(lock) {
            check(preferences(context).commitChanges { putString(key, sealed) }) { "Feed password could not be saved" }
            byHost = null
        }
    }

    fun remove(context: Context, feedUrl: String) {
        val key = key(feedUrl) ?: return
        synchronized(lock) {
            preferences(context).commitChanges { remove(key) }
            byHost = null
        }
    }

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context): Map<String, List<Pair<String, Credential>>> {
        byHost?.let { return it }
        synchronized(lock) {
            byHost?.let { return it }
            val rows = preferences(context).all.mapNotNull { (key, value) ->
                val text = (value as? String)?.let(::open) ?: return@mapNotNull null
                val json = runCatching { JSONObject(text) }.getOrNull() ?: return@mapNotNull null
                val host = host(key) ?: return@mapNotNull null
                Triple(host, key, Credential(json.optString("u"), json.optString("p")))
            }.groupBy({ it.first }, { it.second to it.third })
            byHost = rows
            return rows
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    private fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    /** Null when the key is gone (restored onto another phone) or the row is damaged. */
    private fun open(text: String): String? = runCatching {
        val (iv, sealed) = text.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(sealed), Charsets.UTF_8)
    }.getOrNull()
}
