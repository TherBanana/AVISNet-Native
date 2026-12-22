package dev.avisnet.next.app.session

import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.data.Session
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * La forma binaria di una [Session] (in chiaro: si cifra subito). Ogni testo e' lunghezza + UTF-8: `writeUTF` ha un
 * limite e la sua eccezione ripete un pezzo del testo, che qui e' un segreto.
 */
internal object SessionCodec {
    private const val VERSION = 1

    fun encode(session: Session): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(VERSION)
            listOf(
                session.province.id,
                session.province.webServiceRoot,
                session.credentials.identity.sectionId,
                session.credentials.identity.donorNumber,
                session.credentials.saltedPassword,
            ).forEach {
                val text = it.toByteArray(Charsets.UTF_8)
                out.writeInt(text.size)
                out.write(text)
            }
        }
        return bytes.toByteArray()
    }

    /** `null` se i byte non sono una sessione intera di una versione nota. */
    fun decode(bytes: ByteArray): Session? = try {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        fun text(): String {
            val size = input.readInt()
            require(size in 0..input.available())
            return ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
        }
        if (input.readUnsignedByte() != VERSION) {
            null
        } else {
            val province = SelectedProvince(text(), text())
            val session = Session(province, Credentials(DonorIdentity(text(), text()), text()))
            session.takeIf { input.available() == 0 }
        }
    } catch (_: Exception) {
        null
    }
}
