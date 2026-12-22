package dev.avisnet.next.app.records

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.card.long
import dev.avisnet.next.app.card.sentenceCased
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.card.today
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.protocol.Merit
import dev.avisnet.next.protocol.Section
import dev.avisnet.next.protocol.Suspension
import dev.avisnet.next.protocol.SuspensionStatus
import java.time.LocalDate

@Composable
fun SuspensionsScreen(model: DonorModel, onBack: () -> Unit, today: LocalDate = today()) = RecordList(
    stringResource(R.string.suspensions_title),
    model.suspensions,
    { it },
    stringResource(R.string.suspensions_empty_title),
    stringResource(R.string.suspensions_empty_body),
    onBack,
) { SuspensionRow(it, today) }

@Composable
private fun SuspensionRow(suspension: Suspension, today: LocalDate) {
    val status = suspension.status(today)
    val current = status == SuspensionStatus.ACTIVE || status == SuspensionStatus.ACTIVE_OVERDUE
    RecordRow(AvisIcons.Pause, highlighted = current) {
        Text(
            stringResource(
                when (status) {
                    SuspensionStatus.ACTIVE -> R.string.suspension_active
                    SuspensionStatus.ACTIVE_OVERDUE -> R.string.suspension_overdue
                    SuspensionStatus.PLANNED -> R.string.suspension_planned
                    SuspensionStatus.ENDED -> R.string.suspension_ended
                },
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(period(suspension))
        suspension.description?.let { Text(it.sentenceCased(), color = Avis.colors.muted) }
    }
}

/** Mai la fine vera e quella prevista insieme, come nell'app ufficiale. */
@Composable
private fun period(suspension: Suspension): String {
    val end = suspension.end
    val expected = suspension.expectedEnd
    return listOf(
        suspension.start?.let { stringResource(R.string.suspension_from, it.long()) },
        when {
            end != null -> stringResource(R.string.suspension_to, end.long())
            expected != null -> stringResource(R.string.suspension_expected, expected.long())
            else -> stringResource(R.string.suspension_open)
        },
    ).filterNotNull().joinToString(", ").replaceFirstChar { it.uppercase() }
}

@Composable
fun MeritsScreen(model: DonorModel, onBack: () -> Unit) = RecordList(
    stringResource(R.string.merits_title),
    model.merits,
    { it },
    stringResource(R.string.merits_empty_title),
    stringResource(R.string.merits_empty_body),
    onBack,
) { MeritRow(it) }

@Composable
private fun MeritRow(merit: Merit) = RecordRow(AvisIcons.Award, highlighted = merit.collected == false) {
    Text(merit.description?.sentenceCased() ?: stringResource(R.string.merit_unnamed), style = MaterialTheme.typography.titleMedium)
    merit.date?.let { Text(it.long(), color = Avis.colors.muted) }
    merit.collected?.let { Text(stringResource(if (it) R.string.merit_collected else R.string.merit_to_collect)) }
}

@Composable
private fun RecordRow(icon: androidx.compose.ui.graphics.vector.ImageVector, highlighted: Boolean, content: @Composable () -> Unit) {
    val colors = Avis.colors
    Line()
    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(48.dp).background(if (highlighted) colors.field else colors.soft, CircleShape), Alignment.Center) {
            Icon(icon, null, tint = if (highlighted) colors.onField else colors.accent)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { content() }
    }
}

@Composable
fun SectionScreen(model: DonorModel, onBack: () -> Unit) = RecordList(
    stringResource(R.string.section_title),
    model.section,
    { listOfNotNull(it) },
    stringResource(R.string.section_empty_title),
    stringResource(R.string.section_empty_body),
    onBack,
) { SectionCard(it) }

@Composable
private fun SectionCard(section: Section) {
    val context = LocalContext.current
    var noApp by rememberSaveable { mutableStateOf(false) }
    // Aprono un'altra app gia' compilata: chiamare o spedire lo decide li' il donatore.
    val open = { intent: Intent ->
        noApp = try {
            context.startActivity(intent)
            false
        } catch (_: ActivityNotFoundException) {
            true
        }
    }
    Column {
        ScreenTitle(section.name?.titleCased(keepParticles = true) ?: stringResource(R.string.section_title), Modifier.padding(top = 8.dp, bottom = 22.dp))
        if (noApp) InlineNotice(stringResource(R.string.section_no_app), Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
        val town = listOfNotNull(section.postalCode, section.town?.titleCased(keepParticles = true)).joinToString(" ")
        val address = listOfNotNull(section.address?.titleCased(keepParticles = true), town.ifEmpty { null })
        val map = { open(Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(address.joinToString(", "))).toUri())) }
        Entry(R.string.section_address, address.joinToString("\n").ifEmpty { null }, R.string.section_map, map.takeIf { section.address != null && section.town != null })
        Phone(R.string.section_phone, section.phone, open)
        Phone(R.string.section_mobile, section.mobile, open)
        Entry(R.string.section_email, section.email, R.string.section_write, { open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", section.email, null))) })
        Entry(R.string.section_fax, section.fax)
        Entry(R.string.section_code, section.nationalCode)
    }
}

@Composable
private fun Phone(label: Int, number: String?, open: (Intent) -> Unit) =
    Entry(label, number, R.string.section_call, { open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))) })

/** Una voce della sezione, assente se il server non ha detto niente; con [onClick] tutta la riga si tocca. */
@Composable
private fun Entry(label: Int, value: String?, action: Int? = null, onClick: (() -> Unit)? = null) {
    if (value == null) return
    val actionText = action?.takeIf { onClick != null }?.let { stringResource(it) }
    Line()
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClickLabel = actionText, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {})
            .heightIn(min = 48.dp)
            .padding(vertical = 13.dp),
    ) {
        Text(stringResource(label), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleMedium)
        if (actionText != null) Text(actionText, Modifier.padding(top = 4.dp), color = Avis.colors.accent, style = MaterialTheme.typography.titleSmall)
    }
}
