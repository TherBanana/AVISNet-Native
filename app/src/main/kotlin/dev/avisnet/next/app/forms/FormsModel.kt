package dev.avisnet.next.app.forms

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.avisnet.next.app.Backend
import dev.avisnet.next.app.Loader
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Un modulo scaricato, da aprire o salvare. */
internal class FormFile(val document: FormDocument, val bytes: ByteArray) {
    val name = fileName(document, bytes)
    val type = mimeOf(name)
}

/** Perche' il modulo toccato non si e' aperto. */
internal sealed interface FormProblem {
    data class Failed(val error: DataError) : FormProblem

    /** Il server non lo consegna, o il collegamento non e' una pagina web. */
    data object Missing : FormProblem

    /** Nessuna app lo apre; [file] nullo per un collegamento. */
    class NoApp(val file: FormFile?) : FormProblem

    class Saved(val ok: Boolean) : FormProblem
}

/** La modulistica: elenchi, e un modulo alla volta da scaricare. Vive nella sessione: lo scaricamento supera una rotazione. */
class FormsModel(
    private val backend: Backend,
    private val scope: CoroutineScope,
    private val onError: (DataError) -> Unit,
    val categories: Loader<List<FormCategory>>,
    private val loader: (Int) -> Loader<List<FormDocument>>,
) {
    private val documents = mutableMapOf<Int, Loader<List<FormDocument>>>()

    fun documents(category: Int): Loader<List<FormDocument>> = documents.getOrPut(category) { loader(category) }

    fun refresh() {
        categories.refresh()
        documents.values.forEach { it.refresh() }
    }

    /** L'ultimo modulo toccato: il suo stato si legge sotto la sua riga. */
    internal var current by mutableStateOf<Int?>(null)
        private set
    internal var downloading by mutableStateOf(false)
        private set

    /** Scaricato e non ancora passato a un'altra app. */
    internal var ready by mutableStateOf<FormFile?>(null)
        private set
    internal var problem by mutableStateOf<FormProblem?>(null)
        private set
    private var job: Job? = null

    /** Un secondo tocco durante lo scaricamento non fa niente. */
    internal fun download(document: FormDocument) {
        if (downloading) return
        touch(document)
        downloading = true
        job = scope.launch {
            when (val result = backend.formFile(document)) {
                is DataResult.Success -> result.value.let { if (it == null) problem = FormProblem.Missing else ready = FormFile(document, it) }
                is DataResult.Failure -> {
                    problem = FormProblem.Failed(result.error)
                    onError(result.error)
                }
            }
            downloading = false
        }
    }

    /** Un collegamento: [opened] falso se nessuna app lo apre, nullo se non e' una pagina web. */
    internal fun link(document: FormDocument, opened: Boolean?) {
        if (downloading) return
        touch(document)
        problem = when (opened) {
            true -> null
            false -> FormProblem.NoApp(null)
            null -> FormProblem.Missing
        }
    }

    internal fun opened(file: FormFile, done: Boolean) {
        if (ready !== file) return
        ready = null
        problem = if (done) null else FormProblem.NoApp(file)
    }

    /** Oltre la schermata, come per i referti: al ritorno dal selettore puo' esserci il blocco. */
    internal fun save(write: suspend () -> Boolean) {
        scope.launch { problem = FormProblem.Saved(write()) }
    }

    private fun touch(document: FormDocument) {
        current = document.id
        ready = null
        problem = null
    }

    /** Uscendo dalla pagina: un modulo che arriva dopo non deve aprirsi da solo. */
    fun leave() {
        job?.cancel()
        downloading = false
        current = null
        ready = null
        problem = null
    }
}

/** I tipi che si passano a un'altra app; il resto (per esempio un'app da installare) si puo' solo salvare. */
private val types = mapOf(
    "pdf" to "application/pdf",
    "doc" to "application/msword",
    "dot" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "odt" to "application/vnd.oasis.opendocument.text",
    "rtf" to "application/rtf",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pps" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "txt" to "text/plain",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "png" to "image/png",
)

internal const val UNKNOWN_TYPE = "application/octet-stream"

internal fun mimeOf(name: String): String = types[name.substringAfterLast('.', "").lowercase()] ?: UNKNOWN_TYPE

/** Il nome del server senza cartelle ne' caratteri che un file non puo' avere; un PDF senza estensione la riceve. */
internal fun fileName(document: FormDocument, bytes: ByteArray): String {
    val raw = document.fileName?.substringAfterLast('/')?.substringAfterLast('\\') ?: document.name.orEmpty()
    val clean = raw.replace(Regex("""[\p{Cntrl}:*?"<>|/\\]"""), " ").trim().trimStart('.').ifEmpty { "modulo-${document.id}" }
    val isPdf = String(bytes, 0, minOf(bytes.size, 5), Charsets.ISO_8859_1) == "%PDF-"
    val extension = clean.substringAfterLast('.', "").takeIf { it.length in 1..5 && ' ' !in it }
        ?.takeUnless { isPdf && it.lowercase() !in types } // "Modulo n.12": quel "12" non e' un'estensione.
    val stem = if (extension == null) clean else clean.dropLast(extension.length + 1)
    return stem.take(80) + if (extension != null) ".$extension" else if (isPdf) ".pdf" else ""
}
