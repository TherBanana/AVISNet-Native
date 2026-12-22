package dev.avisnet.next.app.notices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.agenda.Loading
import dev.avisnet.next.app.agenda.PullList
import dev.avisnet.next.app.agenda.ROME
import dev.avisnet.next.app.agenda.momentText
import dev.avisnet.next.app.card.Extra
import dev.avisnet.next.app.card.extrasOf
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.NotificationType
import java.time.LocalDate

@Composable
fun NoticesScreen(model: DonorModel, padding: PaddingValues, onOpen: (Extra) -> Unit) = Notices(model, padding, LocalDate.now(ROME), onOpen)

@Composable
internal fun Notices(model: DonorModel, padding: PaddingValues, today: LocalDate, onOpen: (Extra) -> Unit) {
    OnScreenStart(model) {
        model.notices.ensure()
        model.menu.ensure()
    }
    val menu by model.menu.state.collectAsStateWithLifecycle()
    val extras = menu.value?.let(::extrasOf).orEmpty()
    val load by model.notices.state.collectAsStateWithLifecycle()
    LaunchedEffect(load.value) { load.value?.let(model.alerts::seen) }
    PullList(padding, load.loading && load.value != null, model.notices::refresh) {
        item {
            Column(Modifier.padding(Gutter, 16.dp, Gutter, 22.dp)) {
                ScreenTitle(stringResource(R.string.tab_notices))
                Text(stringResource(R.string.notices_period), Modifier.padding(top = 6.dp, bottom = 14.dp), color = Avis.colors.muted)
                AlertSwitch(model.alerts, load.value)
            }
        }
        val notices = load.value
        val error = load.error
        when {
            notices == null -> item { if (error != null) ErrorPanel(error, model.notices::refresh) else Loading() }
            else -> {
                if (error != null) {
                    item { InlineNotice(stringResource(R.string.stale_data, error.text().body), Modifier.padding(16.dp, 8.dp)) }
                }
                if (notices.isEmpty()) {
                    item { MessagePanel(stringResource(R.string.notices_empty_title), stringResource(R.string.notices_empty_body)) }
                }
                for (notice in notices) item { NoticeRow(notice, today, extras, onOpen) }
            }
        }
    }
}

/** Un avviso per intero. Titolo e messaggio sono testo del server: semplice testo. */
@Composable
private fun NoticeRow(notice: MobileNotification, today: LocalDate, extras: List<Extra>, onOpen: (Extra) -> Unit) {
    val icon = when (notice.type) {
        NotificationType.SUSPENSION -> AvisIcons.Pause
        NotificationType.MERIT -> AvisIcons.Award
        NotificationType.GENERIC -> AvisIcons.Bell
    }
    val title = notice.title
    val message = notice.message
    Column(Modifier.padding(horizontal = Gutter)) {
        HorizontalDivider(color = Avis.colors.line)
        Row(Modifier.fillMaxWidth().padding(vertical = 18.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(48.dp).background(Avis.colors.soft, CircleShape), Alignment.Center) {
                Icon(icon, null, tint = Avis.colors.accent)
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(title ?: stringResource(R.string.notices_untitled), style = MaterialTheme.typography.titleMedium)
                if (message != null) Text(message)
                momentText(notice.sentOn, notice.sentTime, today)?.let {
                    Text(it, color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        // Come nell'app ufficiale: l'avviso porta alla pagina di cui parla, se la provincia la mostra.
        when (notice.type) {
            NotificationType.SUSPENSION -> Extra.SUSPENSIONS to R.string.suspensions_open
            NotificationType.MERIT -> Extra.MERITS to R.string.merits_open
            NotificationType.GENERIC -> null
        }?.takeIf { it.first in extras }?.let { (extra, label) ->
            TextButton({ onOpen(extra) }, Modifier.padding(start = 52.dp, bottom = 8.dp)) { Text(stringResource(label), color = Avis.colors.accent) }
        }
    }
}
