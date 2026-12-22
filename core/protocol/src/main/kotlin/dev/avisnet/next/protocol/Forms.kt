package dev.avisnet.next.protocol

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.json.put

// The forms a province publishes for its donors (docs/api/20-v2-endpoints.md, sec. 5, dialect D). Reading only. They are the
// same for everybody: no personal data here.

data class FormCategory(val id: Int, val name: String?)

/**
 * One form: a file of the server ([isFile], with its [fileName] when known) or a web page ([link], `null` when what the
 * server wrote is not a web address: nothing else may be opened).
 */
data class FormDocument(val id: Int, val name: String?, val isFile: Boolean, val fileName: String?, val link: String?)

class FormsApi(private val client: AvisClient) {
    /** The categories in use, by name. Rows without a number are dropped: nothing could be asked about them. */
    suspend fun categories(credentials: Credentials): List<FormCategory> =
        client.entity(credentials, "MobileCategoriaDocumento", "GetEntities", listArgument(MAX_ROWS, ORDER) { put("SoloInUso", 1) })
            .resultObjects()
            .mapNotNull { o -> o.int("ID")?.let { FormCategory(it, o.valued("Descrizione")) } }

    /** The visible forms of [category], by name. The category goes out as a string, like the legacy. */
    suspend fun documents(credentials: Credentials, category: Int): List<FormDocument> =
        client.entity(
            credentials,
            "MobileDocumento",
            "GetEntities",
            listArgument(MAX_ROWS, ORDER) {
                put("Visibile", 1)
                put("IDMobileCategoriaDocumento", category.toString())
            },
        ).resultObjects().mapNotNull { o ->
            val id = o.int("ID") ?: return@mapNotNull null
            val isFile = o.int("TipoRisorsa") == 1
            val resource = o.valued("NomeFile")
            FormDocument(id, o.valued("Descrizione"), isFile, resource.takeIf { isFile }, resource?.takeIf { !isFile }?.let(::webAddress))
        }

    private companion object {
        const val MAX_ROWS = 100
        const val ORDER = "Descrizione ASC"
    }
}

/** [text] as an `http`/`https` address (`www.` alone gets `https`), or `null`. */
private fun webAddress(text: String): String? {
    val address = (if (text.startsWith("www.", ignoreCase = true)) "https://$text" else text).replace(" ", "%20")
    val uri = try {
        URI(address)
    } catch (_: URISyntaxException) {
        return null
    }
    return address.takeIf { uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty() }
}

/**
 * Transport of the pages that are not ASMX. Same contract as [HttpPort]: failures are [TransportException], whose message
 * holds host and path only; nothing is logged; `CancellationException` goes through.
 */
interface FilePort {
    /** The bytes of a 2xx answer. */
    suspend fun getBytes(url: String): ByteArray
}

/**
 * The download of a form, as the official app does it: `ScaricaModulo.aspx?IdModulo=`. The page asks for no credentials, and
 * none are sent. Only for the numbers found in [FormsApi.documents]: it must never be used to try others.
 */
class FormFiles(private val server: ProvinceServer, private val files: FilePort) {
    /** The bytes, or `null` when the server delivers nothing (it answers an empty 200 to every failure) or an error page. */
    suspend fun download(document: Int): ByteArray? =
        files.getBytes(server.clientRoot + "Entities/Modulistica/ScaricaModulo.aspx?IdModulo=" + document)
            .takeUnless { it.isEmpty() || isPage(it) }

    private fun isPage(bytes: ByteArray): Boolean {
        val start = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1).removePrefix("\u00EF\u00BB\u00BF").trimStart().lowercase()
        return start.startsWith("<!doctype html") || start.startsWith("<html")
    }
}
