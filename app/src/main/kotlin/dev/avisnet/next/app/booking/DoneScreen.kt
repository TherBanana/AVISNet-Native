package dev.avisnet.next.app.booking

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.card.dayAndMonth
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.LightStatusIcons
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingStatus

/** Il rosso del gesto di donare, uguale nei due temi: sopra ci va testo bianco. */
internal val DonateRed = Color(0xFFD61F2B)
private val DeepRed = Color(0xFFB51621)
private val TextRed = Color(0xFFA5121C)
private val ExamsBlue = Color(0xFF005C93)

/** Prenotato (o richiesta inviata): tutto rosso, l'unica schermata che lo e'; per gli esami, che non sono una donazione, blu e senza goccia. */
@Composable
internal fun DoneScreen(model: BookingModel, onCalendar: () -> Unit, onClose: () -> Unit) {
    val date = model.day ?: return
    val confirmed = model.confirmation?.status == BookingStatus.CONFIRMED
    val time = model.slot?.shown().orEmpty()
    val place = model.chosen(Ask.PLACE)?.shownPlace().orEmpty()
    val exams = model.kind == BookingKind.EXAMS
    LightStatusIcons()
    BoxWithConstraints(Modifier.fillMaxSize().background(if (exams) Avis.colors.field else DonateRed).clipToBounds()) {
        val width = maxWidth
        val height = maxHeight
        if (!exams) Drop(DeepRed, Modifier.align(Alignment.TopCenter).offset(y = height * .1f).requiredWidth(width * 1.4f))
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = height).safeDrawingPadding().padding(horizontal = Gutter),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.heightIn(min = height * .38f))
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    if (confirmed) stringResource(R.string.booking_done_title, date.dayAndMonth()) else stringResource(R.string.booking_proposal_title),
                    Modifier.semantics { heading() },
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.displaySmall,
                )
                Text(
                    if (confirmed) stringResource(R.string.booking_done_details, time, place)
                    else stringResource(R.string.booking_proposal_details, date.dayAndMonth(), time),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp),
                )
                model.doneText?.let { Text(it, color = Color.White, textAlign = TextAlign.Center) }
                if (model.replacing != null) Text(stringResource(R.string.manage_moved_note), color = Color.White, textAlign = TextAlign.Center)
            }
            Column(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
                if (confirmed) {
                    Button(
                        onCalendar,
                        Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = if (exams) ExamsBlue else TextRed),
                    ) { Text(stringResource(R.string.booking_calendar), style = MaterialTheme.typography.labelLarge) }
                }
                TextButton(onClose, Modifier.fillMaxWidth().heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                    Text(stringResource(R.string.booking_to_card), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
