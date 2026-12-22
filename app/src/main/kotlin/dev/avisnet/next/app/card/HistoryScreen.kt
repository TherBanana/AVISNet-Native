package dev.avisnet.next.app.card

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.DonationPage
import dev.avisnet.next.protocol.Donation

/** Le donazioni di una pagina, raggruppate per anno (dal piu' recente; quelle senza data a parte). */
internal class History(
    val total: Int,
    /** L'anno della prima donazione, solo se le abbiamo tutte e tutte datate. */
    val since: Int?,
    val years: List<Pair<Int, List<Donation>>>,
    val undated: List<Donation>,
    val older: Int,
) {
    override fun toString(): String = "History(***)"
}

/** [cardTotal] e' il numero della tessera: se e' piu' alto, ci sono donazioni che qui non compaiono. */
internal fun historyOf(page: DonationPage, cardTotal: Int?): History {
    val total = maxOf(page.total, page.items.size)
    val (dated, undated) = page.items.partition { it.date != null }
    val years = dated.sortedByDescending { it.date }.groupBy { it.date!!.year }.toList()
    val complete = page.remaining == 0 && undated.isEmpty() && (cardTotal ?: 0) <= total
    return History(total, if (complete) years.lastOrNull()?.first else null, years, undated, page.remaining)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(model: DonorModel, onBack: () -> Unit) {
    OnScreenStart(model) { model.donations.ensure() }
    val load by model.donations.state.collectAsStateWithLifecycle()
    val card by model.card.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(stringResource(R.string.history_title), onBack)
        PullToRefreshBox(
            isRefreshing = load.loading && load.loaded,
            onRefresh = model.donations::refresh,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            val cardTotal = card.value?.profile?.summary?.totalDonations
            val history = load.value?.let { page -> remember(page, cardTotal) { historyOf(page, cardTotal) } }
            val error = load.error
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Gutter, end = Gutter, bottom = bottom + Gutter)) {
                if (history == null) {
                    item {
                        if (error != null) {
                            ErrorPanel(error, onRetry = model.donations::refresh)
                        } else {
                            Text(stringResource(R.string.loading), Modifier.padding(vertical = 24.dp), color = Avis.colors.muted)
                        }
                    }
                } else {
                    if (error != null) item { InlineNotice(stringResource(R.string.stale_data, error.text().title), Modifier.padding(bottom = 12.dp)) }
                    if (history.total == 0) {
                        item { MessagePanel(stringResource(R.string.history_empty_title), stringResource(R.string.history_empty_body)) }
                    } else {
                        item { Total(history) }
                        items(history.years, key = { it.first }) { (year, donations) -> YearRow(year.toString(), donations) }
                        if (history.undated.isNotEmpty()) item(key = "undated") { YearRow(null, history.undated) }
                        if (history.older > 0) {
                            item {
                                Line()
                                Text(
                                    pluralStringResource(R.plurals.history_older, history.older, history.older),
                                    Modifier.padding(vertical = 14.dp),
                                    color = Avis.colors.muted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Total(history: History) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 28.dp).semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        BasicText(
            history.total.toString(),
            style = MaterialTheme.typography.displayLarge.copy(color = Avis.colors.drop, lineHeight = 1.em),
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 40.sp, maxFontSize = 128.sp, stepSize = 2.sp),
        )
        Text(
            history.since?.let { pluralStringResource(R.plurals.history_since, history.total, it) }
                ?: pluralStringResource(R.plurals.history_word, history.total),
            Modifier.padding(bottom = 18.dp),
            style = MaterialTheme.typography.headlineMedium,
        )
    }
}

@Composable
private fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Avis.colors.line))

/** Un anno ([year] nullo: senza data) con le sue gocce; un tocco apre il dettaglio di ogni donazione. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun YearRow(year: String?, donations: List<Donation>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.history_expanded else R.string.history_collapsed)
    val count = pluralStringResource(R.plurals.card_donations, donations.size, donations.size)
    Line()
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(if (expanded) R.string.history_hide else R.string.history_show)) { expanded = !expanded }
            .semantics { stateDescription = state }
            .heightIn(min = 48.dp)
            .padding(vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                year ?: stringResource(R.string.history_undated),
                Modifier.width(62.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).padding(end = 8.dp),
                style = MaterialTheme.typography.headlineSmall,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                FlowRow(
                    Modifier.semantics { contentDescription = count },
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    repeat(donations.size) { Drop(Avis.colors.drop, Modifier.width(24.dp)) }
                }
                val days = donations.mapNotNull { it.date?.dayAndMonth() }
                if (days.isNotEmpty()) {
                    val shown = days.take(2).joinToString(", ")
                    val more = days.size - 2
                    Text(
                        if (more > 0) pluralStringResource(R.plurals.history_more_in_year, more, shown, more) else shown,
                        color = Avis.colors.muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (expanded) donations.forEach { Detail(it) }
    }
}

@Composable
private fun Detail(donation: Donation) {
    Column {
        Text(donation.date?.long() ?: stringResource(R.string.history_unknown_date), style = MaterialTheme.typography.titleSmall)
        val what = listOfNotNull(
            donation.time?.let { stringResource(R.string.card_at_time, it.short()) },
            donation.donationType?.midSentence(),
        ).joinToString(", ")
        if (what.isNotEmpty()) Text(what.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
        donation.collectionPoint?.let {
            Text(it.titleCased(keepParticles = true), color = Avis.colors.muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
