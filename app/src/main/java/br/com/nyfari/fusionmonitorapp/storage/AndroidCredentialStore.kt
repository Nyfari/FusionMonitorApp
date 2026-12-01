package br.com.nyfari.fusionmonitorapp.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.KeyPairGeneratorSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.nio.charset.Charset
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Calendar
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.security.auth.x500.X500Principal

/**
 * Armazenamento seguro de credenciais pareadas (`token`, `deviceId`, `serverId`) com
 * criptografia adaptativa por nível de API (SE-02):
 * - API 23+: chave AES-256-GCM gerenciada pelo Android Keystore ([Api23KeyStoreCrypto]).
 * - API 18–22: chave AES-256 embrulhada por par RSA-2048 no Android Keystore ([Api18KeyStoreCrypto]).
 * - API 17 (Android 4.2): fallback em `MODE_PRIVATE` protegido pelo sandbox UID + `allowBackup=false`.
 *
 * As implementações específicas de API 18+ e API 23+ ficam em classes auxiliares separadas
 * para que o verificador Dalvik da API 17 não encontre referências diretas a classes ausentes.
 */
class AndroidCredentialStore(context: Context) : CredentialStore {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    override fun getAll(): List<SavedPc> = synchronized(lock) {
        loadMap().values.sortedByDescending { it.lastConnectedAtMs }
    }

    override fun getByServerId(serverId: String): SavedPc? = synchronized(lock) {
        loadMap()[serverId]
    }

    override fun save(pc: SavedPc) = synchronized(lock) {
        val current = loadMap()
        current[pc.serverId] = pc
        persistMap(current)
    }

    override fun remove(serverId: String) = synchronized(lock) {
        val current = loadMap()
        if (current.remove(serverId) != null) {
            persistMap(current)
        }
    }

    override fun clear() = synchronized(lock) {
        prefs.edit().remove(KEY_PAYLOAD).apply()
    }

    private fun loadMap(): LinkedHashMap<String, SavedPc> {
        val stored = prefs.getString(KEY_PAYLOAD, null) ?: return LinkedHashMap()
        val plaintext = decryptPayload(stored) ?: return LinkedHashMap()
        val result = LinkedHashMap<String, SavedPc>()
        try {
            val array = JSONArray(plaintext)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val serverId = obj.optString("serverId", "")
                val deviceId = obj.optString("deviceId", "")
                val token = obj.optString("token", "")
                if (serverId.isEmpty() || deviceId.isEmpty() || token.isEmpty()) continue

                val hostsArr = obj.optJSONArray("knownHosts")
                val hosts = ArrayList<String>()
                if (hostsArr != null) {
                    for (j in 0 until hostsArr.length()) {
                        val h = hostsArr.optString(j, "")
                        if (h.isNotEmpty()) hosts.add(h)
                    }
                }
                val lastHost = obj.optString("lastHost", hosts.firstOrNull().orEmpty())
                val prefInterval = if (obj.has("preferredIntervalMs") && !obj.isNull("preferredIntervalMs")) {
                    obj.optInt("preferredIntervalMs")
                } else {
                    null
                }

                result[serverId] = SavedPc(
                    serverId = serverId,
                    deviceId = deviceId,
                    token = token,
                    pcName = obj.optString("pcName", lastHost),
                    lastHost = lastHost,
                    lastPort = obj.optInt("lastPort", ProtocolConstants.DEFAULT_PORT),
                    path = obj.optString("path", ProtocolConstants.DEFAULT_PATH),
                    knownHosts = if (hosts.isEmpty() && lastHost.isNotEmpty()) listOf(lastHost) else hosts,
                    preferredIntervalMs = prefInterval,
                    lastConnectedAtMs = obj.optLong("lastConnectedAtMs", 0L)
                )
            }
        } catch (_: Exception) {
            return LinkedHashMap()
        }
        return result
    }

    private fun persistMap(map: Map<String, SavedPc>) {
        val array = JSONArray()
        for (pc in map.values) {
            val obj = JSONObject()
            obj.put("serverId", pc.serverId)
            obj.put("deviceId", pc.deviceId)
            obj.put("token", pc.token)
            obj.put("pcName", pc.pcName)
            obj.put("lastHost", pc.lastHost)
            obj.put("lastPort", pc.lastPort)
            obj.put("path", pc.path)
            val hostsArr = JSONArray()
            for (h in pc.orderedHosts()) hostsArr.put(h)
            obj.put("knownHosts", hostsArr)
            if (pc.preferredIntervalMs != null) {
                obj.put("preferredIntervalMs", pc.preferredIntervalMs)
            }
            obj.put("lastConnectedAtMs", pc.lastConnectedAtMs)
            array.put(obj)
        }
        val encoded = encryptPayload(array.toString())
        prefs.edit().putString(KEY_PAYLOAD, encoded).apply()
    }

    private fun encryptPayload(plaintext: String): String {
        val bytes = plaintext.toByteArray(UTF8)
        return try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                    PREFIX_GCM_V1 + Api23KeyStoreCrypto.encrypt(bytes)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2 -> {
                    PREFIX_CBC_V1 + Api18KeyStoreCrypto.encrypt(appContext, prefs, bytes)
                }
                else -> PREFIX_PLAIN_API17 + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        } catch (_: Throwable) {
            // Fallback seguro ao sandbox MODE_PRIVATE em dispositivos com Keystore corrompido
            PREFIX_PLAIN_API17 + Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }

    private fun decryptPayload(stored: String): String? = try {
        when {
            stored.startsWith(PREFIX_GCM_V1) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                String(Api23KeyStoreCrypto.decrypt(stored.removePrefix(PREFIX_GCM_V1)), UTF8)
            }
            stored.startsWith(PREFIX_CBC_V1) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2 -> {
                String(Api18KeyStoreCrypto.decrypt(appContext, prefs, stored.removePrefix(PREFIX_CBC_V1)), UTF8)
            }
            stored.startsWith(PREFIX_PLAIN_API17) -> {
                String(Base64.decode(stored.removePrefix(PREFIX_PLAIN_API17), Base64.NO_WRAP), UTF8)
            }
            else -> null
        }
    } catch (_: Throwable) {
        null
    }

    companion object {
        private const val PREFS_NAME = "nyfusion_credentials"
        private const val KEY_PAYLOAD = "pcs_v1"
        internal const val KEY_WRAPPED_AES = "wrapped_aes_v1"
        internal const val ANDROID_KEYSTORE = "AndroidKeyStore"
        internal const val ALIAS_AES_23 = "nyfusion_creds_aes_v1"
        internal const val ALIAS_RSA_18 = "nyfusion_creds_rsa_v1"
        private const val PREFIX_GCM_V1 = "gcm1:"
        private const val PREFIX_CBC_V1 = "cbc1:"
        private const val PREFIX_PLAIN_API17 = "p17:"
        private val UTF8: Charset = Charset.forName("UTF-8")
    }
}

@RequiresApi(Build.VERSION_CODES.M)
private object Api23KeyStoreCrypto {

    fun encrypt(plainBytes: ByteArray): String {
        val key = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainBytes)
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): ByteArray {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
        val key = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherBytes)
    }

    private fun getOrCreateAesKey(): SecretKey {
        val ks = KeyStore.getInstance(AndroidCredentialStore.ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(AndroidCredentialStore.ALIAS_AES_23, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            AndroidCredentialStore.ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            AndroidCredentialStore.ALIAS_AES_23,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}

@RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR2)
private object Api18KeyStoreCrypto {

    fun encrypt(appContext: Context, prefs: SharedPreferences, plainBytes: ByteArray): String {
        val key = getOrCreateRsaWrappedAesKey(appContext, prefs)
        val iv = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))
        val cipherBytes = cipher.doFinal(plainBytes)
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decrypt(appContext: Context, prefs: SharedPreferences, encoded: String): ByteArray {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, 16)
        val cipherBytes = combined.copyOfRange(16, combined.size)
        val key = getOrCreateRsaWrappedAesKey(appContext, prefs)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))
        return cipher.doFinal(cipherBytes)
    }

    @Suppress("DEPRECATION")
    private fun getOrCreateRsaWrappedAesKey(appContext: Context, prefs: SharedPreferences): SecretKey {
        val ks = KeyStore.getInstance(AndroidCredentialStore.ANDROID_KEYSTORE).apply { load(null) }
        if (!ks.containsAlias(AndroidCredentialStore.ALIAS_RSA_18)) {
            val start = Calendar.getInstance()
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 25) }
            val spec = KeyPairGeneratorSpec.Builder(appContext)
                .setAlias(AndroidCredentialStore.ALIAS_RSA_18)
                .setSubject(X500Principal("CN=NyFusionMobile"))
                .setSerialNumber(BigInteger.ONE)
                .setStartDate(start.time)
                .setEndDate(end.time)
                .build()
            val kpg = KeyPairGenerator.getInstance("RSA", AndroidCredentialStore.ANDROID_KEYSTORE)
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }

        val wrappedEncoded = prefs.getString(AndroidCredentialStore.KEY_WRAPPED_AES, null)
        if (wrappedEncoded != null) {
            val privateKey = ks.getKey(AndroidCredentialStore.ALIAS_RSA_18, null)
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.DECRYPT_MODE, privateKey)
            val rawKey = cipher.doFinal(Base64.decode(wrappedEncoded, Base64.NO_WRAP))
            return SecretKeySpec(rawKey, "AES")
        }

        val rawKey = ByteArray(32).apply { SecureRandom().nextBytes(this) }
        val publicKey = ks.getCertificate(AndroidCredentialStore.ALIAS_RSA_18).publicKey
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val wrapped = cipher.doFinal(rawKey)
        prefs.edit()
            .putString(AndroidCredentialStore.KEY_WRAPPED_AES, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .apply()
        return SecretKeySpec(rawKey, "AES")
    }
}
