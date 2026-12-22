package dev.avisnet.next.app.session

import android.security.keystore.KeyPermanentlyInvalidatedException
import dev.avisnet.next.data.Session
import dev.avisnet.next.data.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.InvalidKeyException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** La chiave AES con cui si cifra la sessione: in app sta nel Keystore, nei test in memoria. */
internal interface SessionKeys {
    /** La chiave di adesso, o `null` se non c'e'. */
    fun existing(): SecretKey?

    /** La chiave di adesso, creandola se manca. */
    fun getOrCreate(): SecretKey

    fun delete()
}

private const val FORMAT: Byte = 1
private const val IV_SIZE = 12
private const val TAG_BITS = 128
private const val MAX_FILE_BYTES = 64 * 1024

// La versione e' anche dentro l'AAD: nessuno puo' far leggere un file con le regole di un altro formato.
private val AAD = "dev.avisnet.next.session".toByteArray() + FORMAT

/**
 * La sessione cifrata con AES-GCM in [file]: `[formato][IV][testo cifrato e tag]`. Il contratto e' quello di
 * [SessionStore]. Nessun log, di nessun tipo.
 */
internal class EncryptedSessionStore(private val file: File, private val keys: SessionKeys) : SessionStore {
    private val lock = Mutex()
    private val temporary = File(file.path + ".tmp")

    override suspend fun load(): Session? = io {
        try {
            temporary.delete()
            if (!file.exists()) return@io null
            require(file.length() <= MAX_FILE_BYTES)
            val bytes = file.readBytes()
            if (bytes.size <= 1 + IV_SIZE + TAG_BITS / 8 || bytes[0] != FORMAT) return@io discard()
            val key = try {
                keys.existing() ?: return@io discard()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Un Keystore che non risponde puo' riprendersi: la sessione resta, per questa volta non c'e'.
                return@io null
            }
            val plain = try {
                open(key, bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AEADBadTagException) {
                return@io discard()
            } catch (_: KeyPermanentlyInvalidatedException) {
                return@io discard()
            } catch (_: Exception) {
                return@io null
            }
            SessionCodec.decode(plain) ?: discard()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            discard()
        }
    }

    override suspend fun save(session: Session): Unit = io<Unit> {
        val sealed = seal(SessionCodec.encode(session))
        try {
            FileOutputStream(temporary).use {
                it.write(sealed)
                it.fd.sync()
            }
            // Non AtomicFile: se la rinomina fallisce scrive nel log e tace, e il salvataggio sembrerebbe riuscito.
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    override suspend fun clear(): Unit = io<Unit> {
        var failure: IOException? = null
        for (leftover in listOf(file, temporary)) {
            try {
                Files.deleteIfExists(leftover.toPath())
            } catch (_: IOException) {
                failure = IOException("session file not deleted")
            }
        }
        // La chiave si cancella comunque: senza, quello che resta non si legge piu'.
        try {
            keys.delete()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Senza il file la chiave non protegge piu' niente: l'uscita e' riuscita.
        }
        failure?.let { throw it }
    }

    /** Toglie un file che non si puo' piu' leggere, con la sua chiave. */
    private fun discard(): Session? {
        runCatching { file.delete() }
        runCatching { keys.delete() }
        return null
    }

    private fun seal(plain: ByteArray): ByteArray = try {
        encrypt(keys.getOrCreate(), plain)
    } catch (e: Exception) {
        // Una chiave inservibile non deve impedire per sempre di accedere: se ne fa una nuova.
        if (e !is InvalidKeyException && e !is UnrecoverableKeyException) throw e
        keys.delete()
        encrypt(keys.getOrCreate(), plain)
    }

    private fun encrypt(key: SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // L'IV lo sceglie il cifrario: e' nuovo a ogni salvataggio.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(AAD)
        check(cipher.iv.size == IV_SIZE)
        return byteArrayOf(FORMAT) + cipher.iv + cipher.doFinal(plain)
    }

    private fun open(key: SecretKey, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 1, IV_SIZE))
        cipher.updateAAD(AAD)
        return cipher.doFinal(bytes, 1 + IV_SIZE, bytes.size - 1 - IV_SIZE)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    override fun toString(): String = "EncryptedSessionStore(***)"
}
