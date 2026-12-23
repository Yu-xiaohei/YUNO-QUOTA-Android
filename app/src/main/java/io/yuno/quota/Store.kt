package io.yuno.quota

import android.content.Context
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.net.toUri
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object Store {
    private val current = MutableStateFlow<Dashboard?>(null)
    val state = current.asStateFlow()
    private fun prefs(c: Context) = c.getSharedPreferences("quota.local", Context.MODE_PRIVATE)

    @Synchronized fun snapshot(context: Context): Dashboard {
        current.value?.let { return it }
        val result = prefs(context).getString("data", null)?.let(::dashboardFromJson) ?: Dashboard()
        current.value = result
        return result
    }

    @Synchronized fun change(context: Context, transform: (Dashboard) -> Dashboard): Dashboard {
        val before = snapshot(context)
        val data = transform(before).pruneLimits()
        if (data == before) return before
        val edit = prefs(context).edit().putString("data", data.encode())
        val live = data.sources.map { it.rev }.toSet()
        val removed = before.sources.filter { it.rev !in live }
        val documents = removed.mapNotNull { document(context, it) }
        removed.forEach { edit.remove("key.${it.rev}") }
        // Credential removals run on IO and must survive immediate process termination.
        if (removed.isEmpty()) edit.apply() else check(edit.commit())
        current.value = data
        documents.forEach { releaseUnusedFile(context, it) }
        removed.filter { it.phoneCodex }.forEach { PhoneCodex.discard(context, it.rev) }
        return data
    }

    private fun document(context: Context, source: Source): String? =
        if (!source.legacyDocument) null else runCatching { secret(context, source) }.getOrNull()

    @Synchronized private fun releaseUnusedFile(context: Context, document: String) {
        if (snapshot(context).sources.any { document(context, it) == document }) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(document.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private const val ALIAS = "io.yuno.quota.queries.v1"

    @Synchronized private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    private fun cipher(source: Source, iv: ByteArray? = null): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (iv == null) init(Cipher.ENCRYPT_MODE, key())
            else init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            // A saved credential cannot be reused by changing the destination in a template.
            updateAAD("${source.rev}\n${source.base}\n${source.path}\n${source.adapter}".toByteArray())
            if (source.adapter == Adapter.NEW_API_USER) updateAAD(source.newApiUserId.toByteArray())
        }

    fun hasSecret(context: Context, source: Source) =
        if (source.adapter.isSubscription) source.phoneCodex && source.active
        else prefs(context).contains("key.${source.rev}")

    fun secret(context: Context, source: Source): String? {
        val encoded = prefs(context).getString("key.${source.rev}", null) ?: return null
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        val plain = cipher(source, data.copyOfRange(0, 12)).doFinal(data, 12, data.size - 12)
        return try { plain.decodeToString() } finally { plain.fill(0) }
    }

    fun add(context: Context, source: Source, token: String? = null) {
        val encoded = if (source.adapter.isSubscription) {
            require(token == null && (source.phoneCodex || source.manual))
            null
        } else {
            val crypt = cipher(source)
            val bytes = requireNotNull(token).toByteArray()
            val sealed = try { crypt.iv + crypt.doFinal(bytes) } finally { bytes.fill(0) }
            Base64.encodeToString(sealed, Base64.NO_WRAP)
        }
        synchronized(this) {
            val before = snapshot(context)
            val sources = if (before.sources.any { it.id == source.id })
                before.sources.map { if (it.id == source.id) source else it }
            else before.sources + source
            val data = before.copy(sources = sources, primary = before.main?.takeIf { it.active }?.id ?: source.id)
                .pruneLimits()
            val edit = prefs(context).edit().putString("key.${source.rev}", encoded).putString("data", data.encode())
            val replaced = before.sources.firstOrNull { it.id == source.id && it.rev != source.rev }
            val oldFile = replaced?.let { document(context, it) }
            if (replaced != null) edit.remove("key.${replaced.rev}")
            check(edit.commit())
            current.value = data
            if (replaced?.phoneCodex == true) PhoneCodex.discard(context, replaced.rev)
            if (oldFile != null && oldFile != token) releaseUnusedFile(context, oldFile)
        }
    }
}
