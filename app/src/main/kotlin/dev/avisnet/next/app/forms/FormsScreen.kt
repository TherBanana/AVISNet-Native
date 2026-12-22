package dev.avisnet.next.app.forms

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.records.Line
import dev.avisnet.next.app.records.RecordList
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * I moduli della provincia, per categoria. Un tocco scarica il file e lo passa all'app del telefono che lo apre, o apre la
 * pagina web. [share] si cambia solo nei test: su Windows `FileProvider` non riconosce i percorsi.
 */
@Composable
fun FormsScreen(model: DonorModel, onBack: () -> Unit, share: (Context, File) -> Uri = ::uriOf) {
    val forms = model.forms
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    val ready = forms.ready
    LaunchedEffect(ready) { if (ready != null) forms.opened(ready, context.open(ready, share)) }
    val load by forms.categories.state.collectAsStateWithLifecycle()
    val alone = load.value?.size == 1
    RecordList(
        stringResource(R.string.forms_title),
        forms.categories,
        { it },
        stringResource(R.string.forms_empty_title),
        stringResource(R.string.forms_empty_body),
        onBack,
        onRefresh = forms::refresh,
    ) { CategoryRow(it, forms, alone) }
}

@Composable
private fun CategoryRow(category: FormCategory, forms: FormsModel, alone: Boolean) {
    var expanded by rememberSaveable(category.id) { mutableStateOf(alone) }
    val state = stringResource(if (expanded) R.string.history_expanded else R.string.history_collapsed)
    Line()
    Text(
        category.name ?: stringResource(R.string.forms_other),
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(if (expanded) R.string.forms_hide else R.string.forms_show)) { expanded = !expanded }
            .semantics { stateDescription = state }
            .heightIn(min = 48.dp)
            .padding(vertical = 15.dp),
        style = MaterialTheme.typography.titleMedium,
    )
    if (expanded) Documents(category.id, forms)
}

@Composable
private fun Documents(category: Int, forms: FormsModel) {
    val loader = forms.documents(category)
    LaunchedEffect(loader) { loader.ensure() }
    val load by loader.state.collectAsStateWithLifecycle()
    val documents = load.value
    val error = load.error
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 14.dp)) {
        when {
            documents == null && error == null -> Text(stringResource(R.string.loading), color = Avis.colors.muted)
            error != null -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val text = error.text()
                InlineNotice("${text.title}. ${text.body}")
                SideButton(stringResource(R.string.retry), loader::refresh)
            }
            documents.isNullOrEmpty() -> Text(stringResource(R.string.forms_category_empty), color = Avis.colors.muted)
        }
        documents?.forEach { DocumentRow(it, forms) }
    }
}

@Composable
private fun DocumentRow(document: FormDocument, forms: FormsModel) {
    val context = LocalContext.current
    val current = forms.current == document.id
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !forms.downloading, onClickLabel = stringResource(R.string.forms_open), role = Role.Button) {
                if (document.isFile) forms.download(document) else forms.link(document, document.link?.let { context.view(Intent(Intent.ACTION_VIEW, it.toUri().normalizeScheme())) })
            }
            .heightIn(min = 48.dp)
            .padding(vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(document.name ?: document.fileName ?: stringResource(R.string.forms_unnamed), color = Avis.colors.accent, style = MaterialTheme.typography.titleSmall)
        val kind = document.fileName?.substringAfterLast('.', "")?.takeIf { it.length in 1..5 }?.uppercase()
        Text(
            when {
                current && forms.downloading -> stringResource(R.string.forms_downloading)
                !document.isFile -> stringResource(R.string.forms_web)
                else -> kind ?: stringResource(R.string.forms_file)
            },
            Modifier.semantics { if (current) liveRegion = LiveRegionMode.Polite },
            color = Avis.colors.muted,
        )
    }
    if (current) forms.problem?.let { Problem(it, forms) }
}

@Composable
private fun Problem(problem: FormProblem, forms: FormsModel) {
    Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val message = when (problem) {
            is FormProblem.Failed -> problem.error.text().let { "${it.title}. ${it.body}" }
            FormProblem.Missing -> stringResource(R.string.forms_missing)
            is FormProblem.NoApp -> stringResource(if (problem.file == null) R.string.forms_no_browser else R.string.forms_no_app)
            is FormProblem.Saved -> stringResource(if (problem.ok) R.string.forms_saved else R.string.forms_not_saved)
        }
        InlineNotice(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        val file = (problem as? FormProblem.NoApp)?.file
        if (file != null) Save(file, forms)
    }
}

@Composable
private fun Save(file: FormFile, forms: FormsModel) {
    val context = LocalContext.current.applicationContext
    val launcher = rememberLauncherForActivityResult(remember(file.type) { ActivityResultContracts.CreateDocument(file.type) }) { target ->
        if (target != null) forms.save { write(context, target, file.bytes) }
    }
    SideButton(stringResource(R.string.forms_save), {
        try {
            launcher.launch(file.name)
        } catch (_: ActivityNotFoundException) {
            forms.save { false }
        }
    })
}

/** "wt": sostituendo un file piu' lungo, la coda del vecchio non deve restare. */
private suspend fun write(context: Context, target: Uri, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
    try {
        context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) } != null
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        // Chi conserva il file e' un'altra app (anche un cloud), e puo' rifiutare in molti modi.
        false
    }
}

private fun uriOf(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.forms", file)

private fun Context.view(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}

/**
 * Passa [file] a un'altra app, che lo puo' solo leggere. La copia sta nella cache (i moduli sono uguali per tutti, niente di
 * personale) finche' non se ne apre un altro. `false` se nessuna app lo apre.
 */
private suspend fun Context.open(file: FormFile, share: (Context, File) -> Uri): Boolean {
    if (file.type == UNKNOWN_TYPE) return false
    val copy = withContext(Dispatchers.IO) {
        try {
            val directory = File(cacheDir, "forms")
            directory.deleteRecursively()
            directory.mkdirs()
            File(directory, file.name).apply { writeBytes(file.bytes) }
        } catch (_: IOException) {
            null
        }
    } ?: return false
    return view(Intent(Intent.ACTION_VIEW).setDataAndType(share(this, copy), file.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
