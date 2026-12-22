package dev.avisnet.next.app.session

import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.data.Session
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

private class MemoryKeys : SessionKeys {
    var key: SecretKey? = null
    var onRead: () -> Unit = {}
    var onCreate: () -> Unit = {}
    var onDelete: () -> Unit = {}

    override fun existing(): SecretKey? {
        onRead()
        return key
    }

    override fun getOrCreate(): SecretKey {
        onCreate()
        return key ?: aes().also { key = it }
    }

    override fun delete() {
        onDelete()
        key = null
    }
}

/** Robolectric serve solo per KeyPermanentlyInvalidatedException; la chiave e' in memoria. */
@RunWith(RobolectricTestRunner::class)
class EncryptedSessionStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val keys = MemoryKeys()
    private val file: File by lazy { File(folder.root, "session") }
    private val store by lazy { EncryptedSessionStore(file, keys) }

    private val session = session("salted-SEGRETO")

    private fun session(salted: String) = Session(
        SelectedProvince("provincia-XYZ", "https://example.test/avis-XYZ"),
        Credentials(DonorIdentity("sezione-741", "donatore-852"), salted),
    )

    @Test fun codec_round_trip_and_rejects_damaged_bytes() {
        val bytes = SessionCodec.encode(session)
        assertEquals(session, SessionCodec.decode(bytes))
        for (size in bytes.indices) assertNull(SessionCodec.decode(bytes.copyOf(size)))
        assertNull(SessionCodec.decode(bytes + 0))
        assertNull(SessionCodec.decode(bytes.clone().also { it[0] = 2 }))
        assertNull(SessionCodec.decode(bytes.clone().also { it[1] = 0x7f }))
    }

    @Test fun codec_accepts_long_and_non_ascii_texts() {
        val long = session("è💧".repeat(30_000))
        assertEquals(long, SessionCodec.decode(SessionCodec.encode(long)))
    }

    @Test fun what_is_saved_is_loaded_again_and_replaced() = runTest {
        assertNull(store.load())
        store.save(session)
        assertEquals(session, EncryptedSessionStore(file, keys).load())
        store.save(session("altro"))
        assertEquals(session("altro"), store.load())
    }

    @Test fun nothing_is_readable_in_the_file() = runTest {
        store.save(session)
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        for (secret in listOf("SEGRETO", "XYZ", "741", "852", "https")) assertFalse(secret in text, secret)
        assertEquals("EncryptedSessionStore(***)", store.toString())
    }

    @Test fun every_save_uses_a_new_iv() = runTest {
        val ivs = List(5) {
            store.save(session)
            file.readBytes().copyOfRange(1, 13).toList()
        }
        assertEquals(5, ivs.toSet().size)
    }

    @Test fun any_changed_byte_loses_the_session_and_deletes_the_file() = runTest {
        store.save(session)
        val good = file.readBytes()
        val key = keys.key
        // Formato, IV (primo e ultimo), testo cifrato e tag (primo e ultimo).
        for (position in listOf(0, 1, 12, 13, good.size / 2, good.size - 16, good.size - 1)) {
            keys.key = key
            file.writeBytes(good.clone().also { it[position] = (it[position] + 1).toByte() })
            assertNull(store.load(), "byte $position")
            assertFalse(file.exists(), "byte $position")
        }
    }

    @Test fun truncated_empty_extended_or_huge_files_are_deleted() = runTest {
        store.save(session)
        val good = file.readBytes()
        val key = keys.key
        val bad = listOf(ByteArray(0), good.copyOf(1), good.copyOf(13), good.copyOf(29), good.copyOf(good.size - 1), good + 0, ByteArray(70_000) { 1 })
        for (bytes in bad) {
            keys.key = key
            file.writeBytes(bytes)
            assertNull(store.load(), "${bytes.size} byte")
            assertFalse(file.exists())
        }
    }

    @Test fun an_unreadable_path_does_not_throw() = runTest {
        file.mkdir()
        assertNull(store.load())
    }

    @Test fun a_changed_or_missing_key_loses_the_session() = runTest {
        for (replacement in listOf(aes(), null)) {
            store.save(session)
            keys.key = replacement
            assertNull(store.load())
            assertFalse(file.exists())
        }
    }

    @Test fun a_keystore_that_does_not_answer_does_not_destroy_the_session() = runTest {
        store.save(session)
        keys.onRead = { throw ProviderException() }
        assertNull(store.load())
        assertTrue(file.exists())
        keys.onRead = {}
        assertEquals(session, store.load())
    }

    @Test fun a_cancellation_is_not_swallowed() = runTest {
        store.save(session)
        keys.onRead = { throw CancellationException() }
        assertFailsWith<CancellationException> { store.load() }
        assertTrue(file.exists())
    }

    @Test fun a_failed_encryption_keeps_the_previous_session() = runTest {
        store.save(session)
        keys.onCreate = { throw ProviderException() }
        assertFailsWith<ProviderException> { store.save(session("nuovo")) }
        keys.onCreate = {}
        assertEquals(session, store.load())
    }

    @Test fun a_failed_write_keeps_the_previous_session() = runTest {
        store.save(session)
        // Una cartella al posto del temporaneo: la scrittura non parte.
        val temporary = File(file.path + ".tmp")
        temporary.mkdirs()
        File(temporary, "x").writeText("x")
        assertFailsWith<IOException> { store.save(session("nuovo")) }
        assertEquals(session, store.load())
    }

    @Test fun an_unusable_key_is_replaced_on_save() = runTest {
        keys.key = javax.crypto.spec.SecretKeySpec(ByteArray(7), "AES")
        store.save(session)
        assertEquals(session, store.load())
    }

    @Test fun clear_removes_file_and_key_also_twice_and_with_a_corrupt_file() = runTest {
        store.clear()
        store.save(session)
        file.writeText("rotto")
        File(file.path + ".tmp").writeText("resto")
        store.clear()
        store.clear()
        assertFalse(file.exists())
        assertFalse(File(file.path + ".tmp").exists())
        assertNull(keys.key)
    }

    @Test fun clear_succeeds_if_only_the_key_cannot_be_deleted() = runTest {
        store.save(session)
        keys.onDelete = { throw ProviderException() }
        store.clear()
        assertFalse(file.exists())
    }

    @Test fun clear_fails_if_the_file_is_still_there() = runTest {
        file.mkdir()
        File(file, "x").writeText("x")
        keys.key = aes()
        assertNotNull(assertFailsWith<IOException> { store.clear() })
        assertNull(keys.key)
        assertContentEquals("x".toByteArray(), File(file, "x").readBytes())
    }
}
