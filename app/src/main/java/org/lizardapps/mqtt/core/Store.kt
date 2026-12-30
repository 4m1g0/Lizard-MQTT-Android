package org.lizardapps.mqtt.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.Settings
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts what is written of passwords and private keys. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** AES-GCM with a key that never leaves the Android Keystore. */
class KeystoreBox : SecretBox {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray =
        Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV)) }.doFinal(sealed, IV, sealed.size - IV)

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "secrets"
        const val MODE = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

/** The file appears complete or not at all. */
fun writeAtomic(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val temporary = File(file.path + ".tmp")
    FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/** The files of the program. [save] functions block: call them out of the main thread, one at a time. */
class Store(private val dir: File, private val box: SecretBox, private val texts: Texts) {
    /** What happened while loading and the user has to know. */
    val notices = mutableListOf<String>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val secretsSerializer = MapSerializer(String.serializer(), String.serializer())
    val schemaDir = File(dir, "schemas")

    private fun <T> read(name: String, serializer: KSerializer<T>, fallback: T): T {
        val file = File(dir, name)
        if (!file.exists()) return fallback
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: IllegalArgumentException) {
            // The message of the parser quotes the file: it is not shown.
            val kept = File(dir, "$name.broken-${System.currentTimeMillis()}")
            file.renameTo(kept)
            notices += texts(R.string.core_broken_file, name, kept.name)
            fallback
        }
    }

    private fun <T> write(name: String, serializer: KSerializer<T>, value: T) =
        writeAtomic(File(dir, name), json.encodeToString(serializer, value).toByteArray())

    fun profiles() = read("profiles.json", ListSerializer(Profile.serializer()), emptyList())
    fun saveProfiles(all: List<Profile>) = write("profiles.json", ListSerializer(Profile.serializer()), all)
    fun settings() = read("settings.json", Settings.serializer(), Settings())
    fun saveSettings(settings: Settings) = write("settings.json", Settings.serializer(), settings)
    fun schemas() = read("schemas.json", ListSerializer(Schema.serializer()), emptyList())
    fun saveSchemas(all: List<Schema>) = write("schemas.json", ListSerializer(Schema.serializer()), all)

    private val secrets: MutableMap<String, String> by lazy { LinkedHashMap(read("secrets.json", secretsSerializer, emptyMap())) }

    @Synchronized fun hasSecret(id: String, kind: String) = "$id.$kind" in secrets

    /** Null if there is none. */
    @Synchronized fun secret(id: String, kind: String): String? {
        val sealed = secrets["$id.$kind"] ?: return null
        return try {
            box.open(Base64.getDecoder().decode(sealed)).decodeToString()
        } catch (_: Exception) {
            throw texts.problem(R.string.core_cannot_decrypt)
        }
    }

    /** null = as it was, "" = remove it. */
    @Synchronized fun setSecret(id: String, kind: String, value: String?) {
        if (value == null) return
        if (value.isEmpty()) {
            if (secrets.remove("$id.$kind") == null) return
        } else {
            val sealed = try { box.seal(value.toByteArray()) } catch (_: Exception) { throw texts.problem(R.string.core_cannot_encrypt) }
            secrets["$id.$kind"] = Base64.getEncoder().encodeToString(sealed)
        }
        write("secrets.json", secretsSerializer, secrets)
    }
}
