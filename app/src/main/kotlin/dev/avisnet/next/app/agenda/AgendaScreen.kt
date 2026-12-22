package dev.avisnet.next.app.agenda

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.Load
import dev.avisnet.next.app.R
import dev.avisnet.next.app.card.sentenceCased
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SectionTitle
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentType
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.toBookingTarget
import java.time.LocalDate

@Composable
fun AgendaScreen(model: DonorModel, padding: PaddingValues, onManage: (Appointment) -> Unit) =
    Agenda(model, padding, LocalDate.now(ROME), onManage)

@Composable
internal fun Agenda(model: DonorModel, padding: PaddingValues, today: LocalDate, onManage: (Appointment) -> Unit = {}) {
    OnScreenStart(model) {
        model.upcoming.ensure()
        model.past.ensure()
        model.menu.ensure()
    }
    val menu by model.menu.state.collectAsStateWithLifecycle()
    val exams = menu.value?.examBooking == true
    val upcoming by model.upcoming.state.collectAsStateWithLifecycle()
    val past by model.past.state.collectAsStateWithLifecycle()
    val refresh = {
        model.upcoming.refresh()
        model.past.refresh()
    }
    PullList(padding, upcoming.refreshing() || past.refreshing(), refresh) {
        item { ScreenTitle(stringResource(R.string.tab_agenda), Modifier.padding(Gutter, 16.dp, Gutter, 20.dp)) }
        val nothing = upcoming.value == null && past.value == null
        val error = upcoming.error
        if (nothing && error != null && past.error != null) {
            // Due letture fallite insieme: un errore solo.
            item { ErrorPanel(error, refresh) }
        } else if (nothing && upcoming.loading && past.loading) {
            item { Loading() }
        } else {
            section(upcoming, model.upcoming::refresh) { upcomingRows(it, today, exams, onManage) }
            section(past, model.past::refresh) { pastRows(it) }
        }
    }
}

private fun Load<*>.refreshing() = loading && value != null

/** Una lettura: i dati (con un avviso se sono vecchi), oppure la rotella o l'errore se non ce ne sono. */
private fun LazyListScope.section(load: Load<AppointmentPage>, retry: () -> Unit, rows: LazyListScope.(AppointmentPage) -> Unit) {
    val page = load.value
    val error = load.error
    if (page == null) {
        item { if (error != null) ErrorPanel(error, retry) else Loading() }
        return
    }
    if (error != null) {
        item { InlineNotice(stringResource(R.string.stale_data, error.text().body), Modifier.padding(16.dp, 8.dp)) }
    }
    rows(page)
}

private val STILL_TO_FIX = setOf(AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT, AppointmentType.WAITING_LIST)

private fun LazyListScope.upcomingRows(page: AppointmentPage, today: LocalDate, exams: Boolean, onManage: (Appointment) -> Unit) {
    // Il server puo' dare come "prossimo" anche un giorno gia' passato: quello non e' piu' in programma. Fa eccezione
    // cio' che e' ancora da fissare (la data puo' essere quella della chiamata): resta, dopo gli appuntamenti veri.
    val (ahead, gone) = page.items.partition { row -> row.date?.let { it >= today } != false }
    val rows = ahead + gone.filter { it.type in STILL_TO_FIX }
    if (rows.isEmpty()) {
        item { MessagePanel(stringResource(R.string.agenda_empty_title), stringResource(R.string.agenda_empty_body)) }
        return
    }
    // Solo cio' che il servizio delle prenotazioni sa spostare o cancellare, e che non e' gia' passato.
    // Gli esami, come nell'ufficiale, solo dove la provincia li fa prenotare ([exams]).
    fun manage(row: Appointment): (() -> Unit)? {
        val target = row.toBookingTarget().takeIf { row in ahead } ?: return null
        return if (target.kind == BookingKind.EXAMS && !exams) null else ({ onManage(row) })
    }
    item { NextCard(rows.first(), manage(rows.first())) }
    if (rows.size > 1) {
        item { SectionTitle(stringResource(R.string.agenda_later), Modifier.padding(Gutter, 26.dp, Gutter, 10.dp)) }
        for (row in rows.drop(1)) item { LaterRow(row, manage(row)) }
    }
}

private fun LazyListScope.pastRows(page: AppointmentPage) {
    if (page.items.isEmpty()) return
    item { SectionTitle(stringResource(R.string.agenda_done), Modifier.padding(Gutter, 26.dp, Gutter, 10.dp)) }
    for (row in page.items) item { PastRow(row) }
    if (page.remaining > 0) {
        item {
            Text(
                pluralStringResource(R.plurals.agenda_older, page.remaining, page.remaining),
                Modifier.padding(Gutter, 12.dp),
                color = Avis.colors.muted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun statusText(type: AppointmentType): Int? = when (type) {
    AppointmentType.SCHEDULED,
    AppointmentType.APPROVED_FROM_PROPOSAL,
    AppointmentType.APPROVED_FROM_CONVOCATION,
    AppointmentType.APPROVED_FROM_WAITING_LIST,
    -> R.string.agenda_status_confirmed
    AppointmentType.EXAMS -> R.string.agenda_exams
    AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT -> R.string.agenda_status_convocation
    AppointmentType.PROPOSAL -> R.string.agenda_status_proposal
    AppointmentType.WAITING_LIST -> R.string.agenda_status_waiting
    AppointmentType.NONE -> null
}

/** Il prossimo appuntamento, sul campo blu, con il giorno enorme. */
@Composable
private fun NextCard(appointment: Appointment, onManage: (() -> Unit)?) {
    val colors = Avis.colors
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .background(colors.field, RoundedCornerShape(28.dp))
            .padding(20.dp, 22.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        val date = appointment.date
        if (date == null) {
            Text(stringResource(R.string.agenda_no_date), color = colors.onField, style = MaterialTheme.typography.headlineMedium)
        } else {
            // Va a capo se il testo ingrandito non ci sta accanto al numero.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    date.dayOfMonth.toString(),
                    Modifier.padding(end = 16.dp).alignBy(LastBaseline),
                    color = colors.onField,
                    style = MaterialTheme.typography.displayLarge,
                )
                Text(
                    "${weekdayText(date)}\n${monthYearText(date)}",
                    Modifier.alignBy(LastBaseline),
                    color = colors.onField,
                    // Col testo grande la data va a capo sotto il numero: li' si allinea a sinistra.
                    textAlign = if (LocalDensity.current.fontScale > 1.3f) TextAlign.Start else TextAlign.End,
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        }
        timeAndActivity(appointment.time, appointment.activity)?.let {
            Spacer(Modifier.height(20.dp))
            Text(it, color = colors.onField, style = MaterialTheme.typography.titleLarge)
        }
        appointment.place?.let {
            Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Icon(AvisIcons.Pin, null, Modifier.size(18.dp), tint = colors.onFieldMuted)
                Text(it.titleCased(keepParticles = true), color = colors.onFieldMuted)
            }
        }
        statusText(appointment.type)?.let {
            Text(stringResource(it), Modifier.padding(top = 10.dp), color = colors.onFieldMuted, style = MaterialTheme.typography.bodyMedium)
        }
        if (onManage != null) {
            Button(
                onManage,
                Modifier.padding(top = 18.dp).fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.onField, contentColor = Color(0xFF005C93)),
            ) { Text(stringResource(R.string.manage_open), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun LaterRow(appointment: Appointment, onManage: (() -> Unit)?) {
    val title = appointment.activity?.sentenceCased()
        ?: stringResource(if (appointment.type == AppointmentType.EXAMS) R.string.agenda_exams else R.string.agenda_appointment)
    val status = statusText(appointment.type)?.let { stringResource(it) }
    val details = listOfNotNull(
        listOfNotNull(appointment.date?.let(::monthYearText), appointment.time?.let { "ore ${timeText(it)}" })
            .joinToString(", ").ifEmpty { null },
        appointment.place?.titleCased(keepParticles = true),
        status,
    )
    AgendaRow(appointment.date, title, details.joinToString("\n"), onManage) {
        if (onManage != null) Icon(AvisIcons.Next, null, Modifier.size(22.dp), tint = Avis.colors.muted)
    }
}

@Composable
private fun PastRow(appointment: Appointment) {
    val exam = appointment.hasExam || appointment.type == AppointmentType.EXAMS
    val title = when {
        appointment.hasDonation -> donationTitle(appointment.activity)
        else -> appointment.activity?.sentenceCased() ?: stringResource(if (exam) R.string.agenda_exams else R.string.agenda_appointment)
    }
    // Il server non collega una donazione a questo appuntamento (saltato, spostato o non idoneo: il motivo non lo dice).
    val missing = !appointment.hasDonation && !exam && statusText(appointment.type) == R.string.agenda_status_confirmed
    val details = listOfNotNull(
        appointment.date?.let(::monthYearText),
        if (missing) stringResource(R.string.agenda_no_donation) else null,
    )
    AgendaRow(appointment.date, title, details.joinToString("\n")) {
        if (exam) Icon(AvisIcons.Exam, stringResource(R.string.agenda_with_exams), tint = Avis.colors.accent)
        if (appointment.hasDonation) Drop(Avis.colors.drop, Modifier.width(20.dp))
        if (missing) Drop(Avis.colors.muted, Modifier.width(20.dp), outlined = true)
    }
}

@Composable
private fun AgendaRow(date: LocalDate?, title: String, details: String, onClick: (() -> Unit)? = null, marks: @Composable () -> Unit = {}) {
    Column(Modifier.padding(horizontal = Gutter)) {
        HorizontalDivider(color = Avis.colors.line)
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClickLabel = stringResource(R.string.manage_open), role = Role.Button, onClick = onClick) else Modifier)
                .padding(vertical = 13.dp)
                .semantics(mergeDescendants = true) {},
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            Text(date?.let(::dayText).orEmpty(), Modifier.widthIn(min = 44.dp), style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (details.isNotEmpty()) Text(details, color = Avis.colors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            marks()
        }
    }
}
