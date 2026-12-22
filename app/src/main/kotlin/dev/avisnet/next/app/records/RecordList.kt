package dev.avisnet.next.app.records

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.Loader
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text

/** Una pagina secondaria con l'elenco letto da [loader]: caricamento, errore, dati vecchi, niente da mostrare, righe. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T, R> RecordList(
    title: String,
    loader: Loader<T>,
    items: (T) -> List<R>,
    emptyTitle: String,
    emptyBody: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit = loader::refresh,
    header: (@Composable () -> Unit)? = null,
    row: @Composable (R) -> Unit,
) {
    OnScreenStart(loader) { loader.ensure() }
    val load by loader.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(title, onBack)
        PullToRefreshBox(
            isRefreshing = load.loading && load.loaded,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            val error = load.error
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = bottom + Gutter)) {
                if (!load.loaded) {
                    item {
                        if (error != null) {
                            ErrorPanel(error, onRetry = loader::refresh)
                        } else {
                            Text(stringResource(R.string.loading), Modifier.padding(vertical = 24.dp), color = Avis.colors.muted)
                        }
                    }
                } else {
                    if (error != null) item { InlineNotice(stringResource(R.string.stale_data, error.text().title), Modifier.padding(bottom = 12.dp)) }
                    @Suppress("UNCHECKED_CAST") // Letto: `null` e' un valore di T.
                    val rows = items(load.value as T)
                    if (rows.isEmpty()) item { MessagePanel(emptyTitle, emptyBody) }
                    if (header != null && rows.isNotEmpty()) item { header() }
                    items(rows) { row(it) }
                }
            }
        }
    }
}

@Composable
internal fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Avis.colors.line))
