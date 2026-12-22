package dev.avisnet.next.app.booking

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.access.Spinner
import dev.avisnet.next.app.access.privacyText
import dev.avisnet.next.app.agenda.timeText
import dev.avisnet.next.app.card.dayAndMonth
import dev.avisnet.next.app.card.sentenceCased
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.protocol.BookingChangeDecision

/** L'appuntamento che c'e' gia': si sposta o si cancella, se la provincia lo permette. */
@Composable
internal fun Manage(model: BookingModel, onClose: () -> Unit) {
    val decision = model.decision
    val error = model.error
    Page(
        top = { TopRow(stringResource(R.string.manage_title), onClose, icon = AvisIcons.Close, label = R.string.close) },
        bottom = if (decision != BookingChangeDecision.Allowed || error != null) null else {
            {
                MainButton(stringResource(R.string.manage_move), model::move, Modifier.fillMaxWidth())
                SideButton(stringResource(R.string.manage_cancel), model::toCancel, Modifier.fillMaxWidth())
            }
        },
    ) {
        Subject(model)
        Problem(model, Modifier.padding(top = 18.dp))
        when {
            error != null -> ErrorPanel(error, model::retry)
            decision == null -> Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { Spinner() }
            decision is BookingChangeDecision.NotAllowed -> InlineNotice(stringResource(if (model.gone) R.string.manage_gone else R.string.manage_not_allowed), Modifier.padding(top = 18.dp))
            decision is BookingChangeDecision.TooLate -> InlineNotice(
                decision.notice?.let(::privacyText)?.ifEmpty { null } ?: pluralStringResource(R.plurals.manage_too_late, decision.minimumDaysBefore, decision.minimumDaysBefore),
                Modifier.padding(top = 18.dp),
            )
            else -> Unit
        }
    }
}

/** Giorno, ora, cosa e dove dell'appuntamento di adesso; o il testo del server, se non si e' arrivati dall'agenda. */
@Composable
private fun ColumnScope.Subject(model: BookingModel) {
    val appointment = model.appointment
    val date = model.oldDate
    if (date != null) {
        Spacer(Modifier.height(12.dp))
        BigDay(date)
        Spacer(Modifier.height(20.dp))
    } else {
        ScreenTitle(stringResource(R.string.manage_heading))
        Spacer(Modifier.height(16.dp))
    }
    if (appointment == null) {
        model.managed?.message?.let { Text(it) }
        return
    }
    appointment.time?.let { Fact(R.string.booking_time, timeText(it)) }
    appointment.activity?.let { Fact(R.string.booking_what, it.sentenceCased()) }
    appointment.place?.let { Fact(R.string.booking_where, it.titleCased(keepParticles = true)) }
    if (model.renamed) model.managed?.message?.let { InlineNotice(it, Modifier.padding(top = 10.dp)) }
}

/** Ultima domanda prima di cancellare: come il riepilogo, il pulsante si accende solo con la spunta. */
@Composable
internal fun CancelScreen(model: BookingModel, onBack: () -> Unit, onAgenda: () -> Unit) {
    Page(
        top = { TopRow(stringResource(R.string.manage_cancel_title), onBack) },
        bottom = {
            Problem(model)
            if (!model.canSend) InlineNotice(stringResource(R.string.booking_off))
            if (model.problem == SendProblem.Unsure) {
                MainButton(stringResource(R.string.booking_to_agenda), onAgenda, Modifier.fillMaxWidth())
            } else {
                MainButton(
                    stringResource(R.string.manage_cancel_send),
                    model::confirmCancel,
                    Modifier.fillMaxWidth(),
                    enabled = model.mayConfirm,
                    busy = model.sending,
                )
            }
        },
    ) {
        Subject(model)
        Tick(model, stringResource(R.string.manage_cancel_checked))
    }
}

@Composable
internal fun Cancelled(model: BookingModel, onAgenda: () -> Unit) {
    val date = model.oldDate
    Page(top = {}, bottom = {
        MainButton(stringResource(R.string.booking_to_agenda), onAgenda, Modifier.fillMaxWidth())
        SideButton(stringResource(R.string.manage_book_again), model::startAgain, Modifier.fillMaxWidth())
    }) {
        Box(Modifier.fillMaxSize().padding(top = 96.dp)) {
            MessagePanel(
                stringResource(R.string.manage_cancelled_title),
                listOfNotNull(date?.let { stringResource(R.string.manage_cancelled_day, it.dayAndMonth()) }, stringResource(R.string.manage_calendar_note)).joinToString("\n\n"),
            )
        }
    }
}
