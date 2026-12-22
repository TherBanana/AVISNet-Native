package dev.avisnet.next.app.booking

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.access.BlockScreen
import dev.avisnet.next.app.access.Spinner
import dev.avisnet.next.app.access.blocks
import dev.avisnet.next.app.access.matches
import dev.avisnet.next.app.agenda.ROME
import dev.avisnet.next.app.agenda.monthYearText
import dev.avisnet.next.app.agenda.timeAndActivity
import dev.avisnet.next.app.agenda.timeText
import dev.avisnet.next.app.agenda.weekdayText
import dev.avisnet.next.app.card.dayAndMonth
import dev.avisnet.next.app.card.sentenceCased
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SearchField
import dev.avisnet.next.app.ui.SectionTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
fun BookingScreen(model: BookingModel, onClose: () -> Unit, onAgenda: () -> Unit) {
    OnScreenStart(model) { model.ensure() }
    BackHandler { if (!model.back()) onClose() }
    when (model.step) {
        BookingStep.CHECK -> Check(model, onClose, onAgenda)
        BookingStep.MANAGE -> Manage(model, onClose)
        BookingStep.CANCEL -> CancelScreen(model, onBack = { if (!model.back()) onClose() }, onAgenda)
        BookingStep.CANCELLED -> Cancelled(model, onAgenda)
        BookingStep.PICK -> Pick(model, onClose, onAgenda)
        BookingStep.SUMMARY -> Summary(model, onBack = { if (!model.back()) onClose() }, onAgenda)
        BookingStep.DONE -> {
            val context = LocalContext.current
            DoneScreen(model, onCalendar = { context.addToCalendar(model) }, onClose)
        }
    }
}

/** Il testo per cio' che si prenota: chi va a fare gli esami non "dona". */
@Composable
internal fun BookingModel.textFor(donation: Int, exams: Int): String = stringResource(if (kind == BookingKind.EXAMS) exams else donation)

internal fun BookingOption.shownType() = label.sentenceCased()
internal fun BookingOption.shownPlace() = label.titleCased(keepParticles = true)
private fun shown(question: Question, option: BookingOption) = if (question.ask == Ask.TYPE) option.shownType() else option.shownPlace()

private val Sides = WindowInsetsSides.Horizontal

/** Riga in alto, contenuto che scorre, e in basso quello che resta sempre a portata di pollice. */
@Composable
internal fun Page(top: @Composable () -> Unit, bottom: (@Composable ColumnScope.() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Avis.colors.background).imePadding()) {
        top()
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing.only(Sides))
                .padding(start = Gutter, end = Gutter, top = 4.dp, bottom = 24.dp),
            content = content,
        )
        if (bottom != null) {
            Column(
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(Sides + WindowInsetsSides.Bottom))
                    .padding(start = Gutter, end = Gutter, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = bottom,
            )
        }
    }
}

/** Un invio e' rimasto senza esito: si guardano gli appuntamenti veri prima di permettere di riprovare. */
@Composable
private fun Check(model: BookingModel, onClose: () -> Unit, onAgenda: () -> Unit) {
    val found = model.found
    val error = model.error
    Page(
        top = { TopRow(stringResource(R.string.booking_title), onClose, icon = AvisIcons.Close, label = R.string.close) },
        bottom = if (found == null) null else {
            {
                MainButton(stringResource(R.string.booking_check_yes), { model.foundIt(); onAgenda() }, Modifier.fillMaxWidth())
                SideButton(stringResource(if (model.checkLeadsToNew) R.string.booking_check_new else R.string.booking_check_no), model::sendAgain, Modifier.fillMaxWidth())
            }
        },
    ) {
        ScreenTitle(stringResource(R.string.booking_check_title))
        Text(stringResource(R.string.booking_check_body), Modifier.padding(top = 12.dp))
        if (model.checkLeadsToNew) Text(stringResource(R.string.booking_check_agenda), Modifier.padding(top = 12.dp))
        when {
            error != null -> ErrorPanel(error, model::retry)
            found == null -> Box(Modifier.fillMaxWidth().padding(64.dp), Alignment.Center) { Spinner() }
            found.isEmpty() -> InlineNotice(stringResource(R.string.booking_check_none), Modifier.padding(top = 20.dp))
            else -> {
                SectionTitle(stringResource(R.string.booking_check_found), Modifier.padding(top = 24.dp, bottom = 10.dp))
                for (item in found) {
                    HorizontalDivider(color = Avis.colors.line)
                    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp).semantics(mergeDescendants = true) {}) {
                        item.date?.let { Text(spokenDay(it).sentenceCased(), style = MaterialTheme.typography.titleLarge) }
                        timeAndActivity(item.time, item.activity)?.let { Text(it) }
                        item.place?.let { Text(it.titleCased(keepParticles = true), color = Avis.colors.muted) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pick(model: BookingModel, onClose: () -> Unit, onAgenda: () -> Unit) {
    val error = model.error
    val question = model.question
    val existing = model.existing
    if (error != null && error.blocks) {
        Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
            TopRow(stringResource(R.string.booking_title), onClose, icon = AvisIcons.Close, label = R.string.close)
            Box(Modifier.weight(1f)) { BlockScreen(error, busy = false, onRetry = model::retry) }
        }
        return
    }
    val calendar = existing == null && question == null && model.week != null
    val title = if (model.replacing == null) model.textFor(R.string.booking_title, R.string.booking_exams_title) else stringResource(R.string.manage_move)
    val day = model.day
    val slot = model.slot
    Page(
        top = { TopRow(title, onClose, icon = AvisIcons.Close, label = R.string.close) },
        bottom = if (!calendar) null else {
            {
                val ready = day != null && slot != null
                MainButton(
                    if (ready) stringResource(R.string.booking_continue, day.dayAndMonth(), slot.shown()) else stringResource(R.string.booking_continue_empty),
                    model::toSummary,
                    Modifier.fillMaxWidth(),
                    enabled = ready,
                )
            }
        },
    ) {
        when {
            existing != null -> Existing(model, existing, onAgenda)
            model.rules?.hidden == true && model.replacing == null -> MessagePanel(stringResource(R.string.booking_hidden_title), stringResource(R.string.booking_hidden_body))
            calendar -> {
                ScreenTitle(model.textFor(R.string.booking_when_question, R.string.booking_exams_when))
                Chips(model)
                Problem(model, Modifier.padding(top = 18.dp))
                Calendar(model)
            }
            error != null -> {
                Chips(model)
                ErrorPanel(error, model::retry)
            }
            question != null && question.options.orEmpty().isNotEmpty() -> Options(model, question)
            model.loading || model.rules == null -> Box(Modifier.fillMaxWidth().padding(64.dp), Alignment.Center) { Spinner() }
            else -> {
                // Vuoto per QUESTA scelta: se c'e' un'alternativa si vede come cambiarla.
                Chips(model)
                val other = model.questions.any { it.chosen != null && it.options.orEmpty().size > 1 }
                val body = stringResource(if (other) R.string.booking_no_options_change else R.string.booking_no_options_body)
                MessagePanel(stringResource(R.string.booking_no_options_title), listOfNotNull(model.rules?.nothingFree, body.takeIf { other || model.rules?.nothingFree == null }).joinToString("\n\n"))
            }
        }
    }
}

@Composable
private fun Existing(model: BookingModel, booking: ExistingBooking, onAgenda: () -> Unit) {
    val manage = model.canManage(booking)
    val title = when (booking.code) {
        ExistingBookingCode.PROPOSAL, ExistingBookingCode.AVISNET_PROPOSAL_MODE -> R.string.booking_existing_proposal
        ExistingBookingCode.CONVOCATION -> R.string.booking_existing_convocation
        ExistingBookingCode.OTHER -> R.string.booking_existing_other
        else -> R.string.booking_existing_title
    }
    val notSent = if (model.existingAfterSend) stringResource(R.string.booking_existing_not_sent) else null
    val body = listOfNotNull(notSent, booking.message ?: booking.date?.let(::spokenDay), if (manage) null else stringResource(R.string.booking_existing_change))
    MessagePanel(stringResource(title), body.joinToString("\n\n")) {
        MainButton(stringResource(R.string.booking_to_agenda), onAgenda)
        if (manage) SideButton(stringResource(R.string.manage_open), model::manageExisting)
    }
}

@Composable
private fun Options(model: BookingModel, question: Question) {
    ScreenTitle(if (question.ask == Ask.TYPE) model.textFor(R.string.booking_what_question, R.string.booking_exams_what) else model.textFor(R.string.booking_where_question, R.string.booking_exams_where))
    Spacer(Modifier.height(20.dp))
    val all = question.options.orEmpty()
    if (question.ask == Ask.TYPE) {
        for (option in all) OptionRow(model, question, option)
        HorizontalDivider(color = Avis.colors.line)
        return
    }
    SearchField(question.query, { question.query = it }, stringResource(R.string.booking_search))
    Spacer(Modifier.height(12.dp))
    val hits = all.filter { matches(it.label, question.query) }
    val (favorites, others) = hits.partition(model::isFavorite)
    if (hits.isEmpty()) Text(stringResource(R.string.booking_no_match), Modifier.padding(vertical = 12.dp), color = Avis.colors.muted)
    if (favorites.isNotEmpty()) {
        SectionTitle(stringResource(R.string.booking_favorites), Modifier.padding(top = 12.dp, bottom = 8.dp))
        for (option in favorites) OptionRow(model, question, option)
        HorizontalDivider(color = Avis.colors.line)
        if (others.isNotEmpty()) SectionTitle(stringResource(R.string.booking_other_places), Modifier.padding(top = 28.dp, bottom = 8.dp))
    }
    for (option in others) OptionRow(model, question, option)
    if (others.isNotEmpty()) HorizontalDivider(color = Avis.colors.line)
}

@Composable
private fun OptionRow(model: BookingModel, question: Question, option: BookingOption) {
    HorizontalDivider(color = Avis.colors.line)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable(role = Role.Button) { model.choose(question, option) }.heightIn(min = 64.dp).padding(vertical = 12.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Text(shown(question, option), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (question.ask == Ask.TYPE) Icon(AvisIcons.Next, null, Modifier.size(22.dp), tint = Avis.colors.muted)
        }
        if (question.ask == Ask.PLACE) {
            val on = model.isFavorite(option)
            IconToggleButton(on, { model.toggleFavorite(option) }, Modifier.size(48.dp)) {
                Icon(
                    if (on) AvisIcons.StarOn else AvisIcons.Star,
                    stringResource(R.string.booking_favorite, option.shownPlace()),
                    tint = if (on) Avis.colors.accent else Avis.colors.muted,
                )
            }
        }
    }
}

/** Cosa e dove, gia' scelti: si toccano per cambiarli, se c'e' alternativa. */
@Composable
private fun Chips(model: BookingModel) {
    val questions = model.questions.filter { it.chosen != null }.sortedBy { it.ask }
    val top = Modifier.padding(top = 18.dp)
    // Col testo grande una sotto l'altra: di fianco le parole si spezzano.
    if (LocalDensity.current.fontScale >= 1.5f) {
        Column(top, Arrangement.spacedBy(10.dp)) { for (question in questions) Chip(model, question, Modifier.fillMaxWidth()) }
    } else {
        Row(top.height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            for (question in questions) Chip(model, question, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun Chip(model: BookingModel, question: Question, modifier: Modifier) {
    val chosen = question.chosen ?: return
    val change = stringResource(R.string.booking_change)
    val open = question.options.orEmpty().size > 1
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Avis.colors.soft)
            .then(if (open) Modifier.clickable(onClickLabel = change, role = Role.Button) { model.change(question) } else Modifier)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(stringResource(if (question.ask == Ask.TYPE) R.string.booking_what else R.string.booking_where), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        Text(shown(question, chosen), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
        if (open) Text(change, color = Avis.colors.accent, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold))
    }
}

/** Righe di [columns] caselle uguali: niente griglia pigra dentro una colonna che scorre. */
@Composable
private fun <T> Grid(items: List<T>, columns: Int, gap: Int, cell: @Composable RowScope.(T) -> Unit) {
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(gap.dp)) {
        for (line in items.chunked(columns)) {
            Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(gap.dp)) {
                for (item in line) cell(item)
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Calendar(model: BookingModel) {
    val week = model.week ?: return
    val large = LocalDensity.current.fontScale >= 1.5f
    val free = model.days
    val shown = shownDays(week, free.orEmpty())
    Row(Modifier.padding(top = 18.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(rangeText(shown).ifEmpty { week.label }, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        Arrow(AvisIcons.Previous, R.string.booking_previous_week, model.hasPrevious, model::previousWeek)
        Arrow(AvisIcons.Next, R.string.booking_next_week, model.hasNext, model::nextWeek)
    }
    Spacer(Modifier.height(8.dp))
    val open = free.orEmpty().mapTo(HashSet()) { it.date }
    Grid(shown, if (large) 3 else maxOf(6, minOf(7, shown.size)), 6) { date -> DayCell(date, if (free == null) null else date in open, date == model.day) { model.pickDay(date) } }

    val error = model.error
    if (error != null) {
        val text = error.text()
        InlineNotice("${text.title}. ${text.body}", Modifier.padding(top = 18.dp))
        SideButton(stringResource(R.string.retry), model::retry, Modifier.padding(top = 10.dp))
        return
    }
    if (free != null && free.isEmpty()) {
        Text(
            stringResource(if (model.hasNext) R.string.booking_no_days else R.string.booking_no_days_last),
            Modifier.padding(top = 18.dp),
            color = Avis.colors.muted,
        )
    }
    val slots = model.slots
    if (model.day != null) SectionTitle(stringResource(R.string.booking_what_time), Modifier.padding(top = 24.dp, bottom = 10.dp))
    when {
        model.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { Spinner() }
        slots == null -> Unit
        slots.isEmpty() -> Text(stringResource(R.string.booking_no_times), color = Avis.colors.muted)
        else -> Grid(slots, if (large) 2 else 3, 8) { slot ->
            val on = slot == model.slot
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (on) Avis.colors.field else Avis.colors.soft)
                    .selectable(on, role = Role.RadioButton) { model.pickSlot(slot) }
                    .padding(vertical = 10.dp),
                Alignment.Center,
            ) {
                Text(slot.shown(), color = if (on) Avis.colors.onField else Avis.colors.ink, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun Arrow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp), enabled = enabled) {
        Icon(icon, stringResource(label), tint = if (enabled) Avis.colors.accent else Avis.colors.line)
    }
}

/** [free] nullo = non si sa ancora: il giorno non si sceglie, ma non si barra. */
@Composable
private fun RowScope.DayCell(date: LocalDate, free: Boolean?, on: Boolean, onClick: () -> Unit) {
    val color = when {
        on -> Avis.colors.onField
        free == true -> Avis.colors.ink
        else -> Avis.colors.muted
    }
    val spoken = spokenDay(date)
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 84.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (on) Avis.colors.field else if (free == true) Avis.colors.soft else Avis.colors.background)
            .selectable(on, enabled = free == true, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = spoken }
            .padding(vertical = 10.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Text(shortWeekday(date), Modifier.clearAndSetSemantics {}, color = color, style = MaterialTheme.typography.bodySmall)
        Text(
            date.dayOfMonth.toString(),
            Modifier.clearAndSetSemantics {},
            color = color,
            style = MaterialTheme.typography.headlineMedium,
            textDecoration = if (free == false) TextDecoration.LineThrough else null,
        )
    }
}

/** Perche' l'ultimo invio non ha prenotato. */
@Composable
internal fun Problem(model: BookingModel, modifier: Modifier = Modifier) {
    val text = when (val problem = model.problem) {
        null -> return
        SendProblem.Unsure -> stringResource(R.string.booking_unsure)
        is SendProblem.Refused -> problem.serverText?.let { stringResource(R.string.booking_refused_text, it) }
            ?: stringResource(if (model.step == BookingStep.MANAGE) R.string.manage_refused else R.string.booking_refused)
        is SendProblem.Failed -> problem.error.text().let { "${it.title}. ${it.body}" }
    }
    InlineNotice(text, modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun Summary(model: BookingModel, onBack: () -> Unit, onAgenda: () -> Unit) {
    val date = model.day ?: return
    val slot = model.slot ?: return
    Page(
        top = { TopRow(stringResource(R.string.booking_summary), onBack) },
        bottom = {
            // Qui e non in fondo al testo che scorre: chi ha appena inviato deve vederlo.
            Problem(model)
            if (!model.canSend) InlineNotice(stringResource(R.string.booking_off))
            if (model.problem == SendProblem.Unsure) {
                MainButton(stringResource(R.string.booking_to_agenda), onAgenda, Modifier.fillMaxWidth())
            } else {
                MainButton(
                    if (model.replacing == null) model.textFor(R.string.booking_send, R.string.booking_exams_send) else stringResource(R.string.manage_move_send),
                    model::confirm,
                    Modifier.fillMaxWidth(),
                    enabled = model.mayConfirm,
                    busy = model.sending,
                    color = if (model.kind == BookingKind.EXAMS) Avis.colors.accent else DonateRed,
                )
            }
        },
    ) {
        Spacer(Modifier.height(12.dp))
        BigDay(date)
        Spacer(Modifier.height(20.dp))
        Fact(R.string.booking_time, slot.shown())
        Fact(R.string.booking_what, model.chosen(Ask.TYPE)?.shownType().orEmpty())
        Fact(R.string.booking_where, model.chosen(Ask.PLACE)?.shownPlace().orEmpty())
        if (model.replacing != null) {
            val old = listOfNotNull(model.oldDate?.dayAndMonth(), model.appointment?.time?.let(::timeText)).joinToString(", ")
            Fact(R.string.manage_instead_of, old.ifEmpty { stringResource(R.string.manage_old) })
        }
        val mustRead = model.rules?.mustRead == true
        Tick(model, stringResource(if (mustRead) R.string.booking_read else R.string.booking_checked)) {
            if (mustRead) {
                SectionTitle(stringResource(R.string.booking_message), Modifier.padding(top = 4.dp))
                Text(
                    model.rules?.toRead ?: stringResource(R.string.booking_message_unreadable),
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** La spunta che accende il pulsante di una scrittura, con sopra quello che c'e' da leggere. */
@Composable
internal fun Tick(model: BookingModel, text: String, above: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(Avis.colors.soft, RoundedCornerShape(20.dp)).padding(18.dp, 12.dp)) {
        above()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(model.read, enabled = !model.sending, role = Role.Checkbox, onValueChange = { model.read = it }),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Checkbox(model.read, onCheckedChange = null)
            Text(text, style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** Il giorno enorme, con giorno della settimana e mese accanto (sotto, col testo ingrandito). */
@Composable
internal fun BigDay(date: LocalDate) {
    val number: @Composable () -> Unit = {
        Text(date.dayOfMonth.toString(), color = Avis.colors.accent, style = MaterialTheme.typography.displayLarge.copy(fontSize = 128.sp, lineHeight = 112.sp))
    }
    val rest: @Composable () -> Unit = {
        Text("${weekdayText(date)}\n${monthYearText(date)}", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    }
    if (LocalDensity.current.fontScale >= 1.3f) {
        number()
        rest()
    } else {
        Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
            number()
            rest()
        }
    }
}

@Composable
internal fun Fact(label: Int, value: String) {
    HorizontalDivider(color = Avis.colors.line)
    Row(Modifier.fillMaxWidth().padding(vertical = 15.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), color = Avis.colors.muted)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End, fontWeight = FontWeight.Bold)
    }
}

/** Apre l'app calendario con l'evento gia' scritto: lo salva il donatore, senza permessi. */
private fun Context.addToCalendar(model: BookingModel) {
    val intent = calendarIntent(
        title = getString(if (model.kind == BookingKind.EXAMS) R.string.booking_exams_calendar else R.string.booking_calendar_title, model.chosen(Ask.TYPE)?.shownType().orEmpty()),
        place = model.chosen(Ask.PLACE)?.shownPlace(),
        date = model.day ?: return,
        time = model.slot?.time,
    )
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // Nessuna app calendario: la prenotazione resta comunque in agenda.
    }
}

internal fun calendarIntent(title: String, place: String?, date: LocalDate, time: java.time.LocalTime?): Intent =
    Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
        putExtra(CalendarContract.Events.TITLE, title)
        if (place != null) putExtra(CalendarContract.Events.EVENT_LOCATION, place)
        // Gli orari sono quelli dell'Italia, ovunque sia il telefono; una giornata intera vuole l'inizio in UTC.
        val start = if (time != null) date.atTime(time).atZone(ROME).toInstant() else date.atStartOfDay(ZoneOffset.UTC).toInstant()
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toEpochMilli())
        if (time != null) putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start.plusSeconds(3600).toEpochMilli())
        else putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
    }
