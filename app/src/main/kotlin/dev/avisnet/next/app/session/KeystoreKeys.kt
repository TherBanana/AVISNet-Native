package dev.avisnet.next.app.session

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private const val PROVIDER = "AndroidKeyStore"
private const val ALIAS = "dev.avisnet.next.session"

/**
 * La chiave AES-256 nel Keystore del telefono: non esportabile e senza richiesta di sblocco. In StrongBox se il
 * telefono ce l'ha e accetta, altrimenti nel Keystore normale.
 */
internal class KeystoreKeys(private val context: Context) : SessionKeys {
    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun existing(): SecretKey? = store().getKey(ALIAS, null) as SecretKey?

    override fun getOrCreate(): SecretKey = existing() ?: create()

    override fun delete() = store().deleteEntry(ALIAS)

    private fun create(): SecretKey {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        ) {
            try {
                return generate(strongBox = true)
            } catch (_: ProviderException) {
                // StrongBoxUnavailableException e affini: si ripiega.
            }
        }
        return generate(strongBox = false)
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) spec.setIsStrongBoxBacked(true)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec.build())
            generateKey()
        }
    }
}
