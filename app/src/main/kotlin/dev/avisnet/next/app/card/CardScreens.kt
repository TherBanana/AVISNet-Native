package dev.avisnet.next.app.card

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.Load
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.DROP_HEIGHT
import dev.avisnet.next.app.ui.DROP_WIDTH
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.LightStatusIcons
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.SectionTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.drawDrop
import dev.avisnet.next.app.ui.dropGrid
import dev.avisnet.next.app.ui.dropPath
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.ProvinceMenu
import dev.avisnet.next.data.Tesserino
import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentType
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** La goccia grande sul campo blu e' dello stesso rosso in entrambi i temi (design). */
private val BigDropRed = Color(0xFFD61F2B)

/** Oltre questo numero non si disegnano altre gocce (diventerebbero puntini); il numero scritto resta quello vero. */
internal const val MAX_DRAWN_DROPS = 240

/** Le altre pagine del donatore; ogni provincia puo' nasconderne qualcuna. */
enum class Extra(@StringRes val title: Int, val icon: ImageVector, val inProfile: Boolean = false) {
    BOOK_EXAMS(R.string.booking_exams_title, AvisIcons.Calendar),
    EXAMS(R.string.exams_title, AvisIcons.Exam),
    SUSPENSIONS(R.string.suspensions_title, AvisIcons.Pause),
    MERITS(R.string.merits_title, AvisIcons.Award),
    SECTION(R.string.section_title, AvisIcons.Pin),
    FORMS(R.string.forms_title, AvisIcons.Form),
    CHOICES(R.string.choices_title, AvisIcons.Choices, inProfile = true),
    AVAILABILITY(R.string.availability_title, AvisIcons.Calendar, inProfile = true),
}

internal fun extrasOf(menu: ProvinceMenu): List<Extra> = Extra.entries.filter {
    when (it) {
        Extra.BOOK_EXAMS -> menu.examBooking
        Extra.EXAMS -> menu.exams
        Extra.SUSPENSIONS -> menu.suspensions
        Extra.MERITS -> menu.merits
        Extra.SECTION -> menu.section
        Extra.FORMS -> menu.forms
        Extra.CHOICES -> menu.choices.anyChoice
        Extra.AVAILABILITY -> menu.choices.availability
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardScreen(
    model: DonorModel,
    padding: PaddingValues,
    onCode: () -> Unit,
    onHistory: () -> Unit,
    onProfile: () -> Unit,
    onAgenda: () -> Unit,
    onOpen: (Extra) -> Unit,
    today: LocalDate = today(),
) {
    OnScreenStart(model) {
        model.card.ensure()
        model.next.ensure()
        model.menu.ensure()
    }
    val card by model.card.state.collectAsStateWithLifecycle()
    val next by model.next.state.collectAsStateWithLifecycle()
    val menu by model.menu.state.collectAsStateWithLifecycle()
    val refreshing = (card.loading && card.loaded) || (next.loading && next.loaded)
    val pull = rememberPullToRefreshState()
    val scroll = rememberScrollState()
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val statusBarPx = with(LocalDensity.current) { statusBar.roundToPx() }
    var fieldHeight by remember { mutableIntStateOf(0) }
    // Il campo blu c'e' sempre tranne quando non c'e' niente da mostrare (errore o donatore assente).
    val hasField = card.value != null || (!card.loaded && card.error == null)
    val underStatusBar by remember { derivedStateOf { scroll.value < fieldHeight - statusBarPx } }
    if (hasField && underStatusBar) LightStatusIcons()

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            model.card.refresh()
            model.next.refresh()
            model.menu.refresh()
        },
        modifier = Modifier.fillMaxSize().background(Avis.colors.background),
        state = pull,
        indicator = { PullToRefreshDefaults.Indicator(pull, refreshing, Modifier.align(Alignment.TopCenter).statusBarsPadding()) },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = padding.calculateBottomPadding())) {
            if (hasField) {
                Field(card.value, statusBar, onCode, onHistory, onProfile, Modifier.onSizeChanged { fieldHeight = it.height })
                Details(card, next, model, today, onAgenda, menu.value?.let(::extrasOf).orEmpty().filterNot { it.inProfile }, onOpen)
            } else {
                Column(Modifier.statusBarsPadding().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val error = card.error
                    if (error != null) {
                        ErrorPanel(error, onRetry = model.card::refresh)
                    } else {
                        MessagePanel(stringResource(R.string.card_not_found_title), stringResource(R.string.card_not_found_body))
                    }
                    // Senza tessera non c'e' l'avatar: l'uscita deve restare raggiungibile.
                    SideButton(stringResource(R.string.card_profile), onProfile)
                }
            }
        }
        if (hasField && !underStatusBar) Box(Modifier.fillMaxWidth().height(statusBar).background(Avis.colors.background))
    }
}

/** Il campo blu: la tessera. [card] nullo = in caricamento, con segnaposto. */
@Composable
private fun Field(card: Tesserino?, statusBar: Dp, onCode: () -> Unit, onHistory: () -> Unit, onProfile: () -> Unit, modifier: Modifier) {
    val colors = Avis.colors
    val profile = card?.profile
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 36.dp, bottomEnd = 36.dp))
            .background(colors.field),
    ) {
        val width = maxWidth
        val scale = (width / 390.dp).coerceAtMost(1f)
        BigDrop(card, Modifier.align(Alignment.TopEnd).offset(x = 52.dp * scale, y = statusBar + 32.dp), 250.dp * scale)

        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .heightIn(min = statusBar + 460.dp * scale)
                .padding(start = Gutter, end = Gutter, top = statusBar + 4.dp, bottom = Gutter),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // La colonna di sinistra si ferma prima della scritta del gruppo.
            val textWidth = width - Gutter * 2 - 110.dp * scale
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        card?.sectionName?.titleCased(keepParticles = true).orEmpty(),
                        Modifier.weight(1f).padding(end = 12.dp),
                        color = colors.onField,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Avatar(initials(profile?.person?.firstName, profile?.person?.lastName), onProfile)
                }
                Spacer(Modifier.height(20.dp))
                if (profile == null) {
                    Placeholder(textWidth * .7f, 36.dp)
                    Spacer(Modifier.height(10.dp))
                    Placeholder(textWidth * .85f, 36.dp)
                    Spacer(Modifier.height(16.dp))
                    Placeholder(textWidth * .6f, 16.dp)
                } else {
                    val names = listOfNotNull(profile.person.firstName, profile.person.lastName).map { it.titleCased() }
                        .ifEmpty { listOf(stringResource(R.string.card_donor)) }
                    Name(names, Modifier.width(textWidth))
                    Spacer(Modifier.height(10.dp))
                    val number = profile.card.displayNumber?.let { stringResource(R.string.card_number, it) }
                    val status = profile.card.status?.sentenceCased()
                    Text(
                        listOfNotNull(number, status).joinToString("\n"),
                        // Qui la goccia e' nel punto piu' largo: a testo ingrandito si va a capo prima di toccarla.
                        Modifier.width(width - Gutter - 202.dp * scale),
                        color = colors.onFieldMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Column {
                Spacer(Modifier.height(24.dp))
                if (profile != null) {
                    Donations(profile.summary.totalDonations, min(214.dp, width - Gutter * 2 - 98.dp * scale), onHistory)
                    profile.person.barcodeText?.let { code ->
                        Spacer(Modifier.height(20.dp))
                        BarcodeCard(code, onCode)
                    }
                } else {
                    val loading = stringResource(R.string.loading)
                    Placeholder(textWidth, 40.dp)
                    Spacer(Modifier.height(20.dp))
                    Box(Modifier.semantics { contentDescription = loading }) { Placeholder(width - Gutter * 2, 84.dp) }
                }
            }
        }
    }
}

@Composable
private fun Placeholder(width: Dp, height: Dp) {
    Box(Modifier.size(width, height).background(Avis.colors.onField.copy(alpha = .14f), RoundedCornerShape(12.dp)))
}

@Composable
private fun BigDrop(card: Tesserino?, modifier: Modifier, width: Dp) {
    val height = width * (DROP_HEIGHT / DROP_WIDTH)
    Box(modifier.size(width, height)) {
        Drop(BigDropRed, Modifier.width(width), glint = true)
        val blood = card?.profile?.blood?.let { bloodOf(it.group, it.rhFactor) } ?: return@Box
        val description = stringResource(R.string.card_blood_description, blood.spoken)
        val side = width * .4f
        Box(
            Modifier
                .offset(x = width * .48f - side / 2, y = height * .59f - side / 2)
                .size(side)
                .clearAndSetSemantics { contentDescription = description },
            Alignment.Center,
        ) {
            BasicText(
                blood.short,
                style = MaterialTheme.typography.displaySmall.copy(color = Avis.colors.onField, lineHeight = 1.em, textAlign = TextAlign.Center),
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 52.sp, stepSize = 1.sp),
            )
        }
    }
}

/**
 * Nome e cognome in un testo solo (l'interlinea stretta del design vale fra le righe, non fra testi separati): grandi,
 * si rimpiccioliscono insieme finche' la riga piu' lunga ci sta, senza mai spezzare una parola.
 */
@Composable
private fun Name(names: List<String>, modifier: Modifier) {
    val lines = names.flatMap(::nameLines)
    BasicText(
        lines.joinToString("\n"),
        modifier.semantics { heading() },
        style = MaterialTheme.typography.displaySmall.copy(color = Avis.colors.onField, lineHeight = 1.05.em),
        // Ogni a capo in piu' supera maxLines, quindi fa rimpicciolire il testo. (Con softWrap = false resterebbe solo la prima riga.)
        maxLines = lines.size,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 44.sp, stepSize = 1.sp),
    )
}

@Composable
private fun Avatar(initials: String, onClick: () -> Unit) {
    val label = stringResource(R.string.card_profile)
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Avis.colors.onField)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center,
    ) {
        // Dentro un cerchio di misura fissa il testo non segue la scala dei caratteri.
        Text(initials, Modifier.clearAndSetSemantics {}, color = Avis.colors.field, style = MaterialTheme.typography.titleSmall, fontSize = with(LocalDensity.current) { 16.dp.toSp() })
    }
}

@Composable
private fun Donations(total: Int?, width: Dp, onHistory: () -> Unit) {
    val colors = Avis.colors
    Column(
        Modifier
            .width(width)
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = stringResource(R.string.card_open_history), role = Role.Button, onClick = onHistory),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        val style = MaterialTheme.typography.titleSmall
        when (total) {
            null -> Text(stringResource(R.string.card_history), color = colors.onField, style = style)
            0 -> {
                Text(pluralStringResource(R.plurals.card_donations, 0, 0), color = colors.onField, style = style)
                Text(stringResource(R.string.card_no_donations), color = colors.onFieldMuted, style = MaterialTheme.typography.bodyMedium)
            }
            else -> {
                Text(pluralStringResource(R.plurals.card_donations, total, total), color = colors.onField, style = style)
                DropGridView(total.coerceAtMost(MAX_DRAWN_DROPS), colors.onField, colors.dropOnField)
            }
        }
    }
}

/** Una goccia per donazione, l'ultima in [last]. */
@Composable
private fun DropGridView(count: Int, color: Color, last: Color) {
    val path = remember { dropPath() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val grid = with(density) { dropGrid(count, Size(constraints.maxWidth.toFloat(), 96.dp.toPx()), 18.dp.toPx()) }
        val dropHeight = grid.width * DROP_HEIGHT / DROP_WIDTH
        val rows = (count + grid.columns - 1) / grid.columns
        val height = with(density) { (rows * (dropHeight + grid.gap) - grid.gap).toDp() }
        Canvas(Modifier.fillMaxWidth().height(height)) {
            repeat(count) { i ->
                val at = Offset((i % grid.columns) * (grid.width + grid.gap), (i / grid.columns) * (dropHeight + grid.gap))
                drawDrop(path, if (i == count - 1) last else color, at, grid.width)
            }
        }
    }
}

@Composable
private fun BarcodeCard(code: String, onCode: () -> Unit) {
    val label = stringResource(R.string.card_show_code)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onCode)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(vertical = 14.dp),
    ) {
        Barcode(code, Modifier.fillMaxWidth().height(56.dp))
    }
}

/** Sotto il campo: avviso sui dati vecchi, prossimo appuntamento, ultima donazione. */
@Composable
private fun Details(card: Load<Tesserino?>, next: Load<Appointment?>, model: DonorModel, today: LocalDate, onAgenda: () -> Unit, extras: List<Extra>, onOpen: (Extra) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = Gutter, end = Gutter, top = 22.dp, bottom = Gutter),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        card.error?.let { InlineNotice(stringResource(R.string.stale_data, it.text().title)) }
        if (card.value == null) return@Column

        // Il dato puo' essere di ieri (app rimasta aperta, rete assente): un giorno passato non e' "prossimo".
        val appointment = next.value?.takeIf { row -> row.date?.let { it >= today } != false }
        val donation = appointment == null || appointment.type.isDonation()
        SectionTitle(stringResource(if (donation) R.string.card_next_donation else R.string.card_next_appointment))
        val error = next.error
        if (error != null) {
            val text = error.text()
            if (next.loaded) {
                InlineNotice(stringResource(R.string.stale_data, text.title))
            } else {
                InlineNotice("${text.title}. ${text.body}")
                SideButton(stringResource(R.string.retry), model.next::refresh)
            }
        }
        when {
            appointment != null -> NextRow(appointment, today, onAgenda)
            next.loaded -> Column(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.card_next_open), onClick = onAgenda).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.card_next_none))
                Text(stringResource(R.string.card_next_open), color = Avis.colors.accent, style = MaterialTheme.typography.titleSmall)
            }
            error == null -> Text(stringResource(R.string.loading), color = Avis.colors.muted)
        }
        card.value.profile.summary.lastDonationOn?.let {
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(1.dp).background(Avis.colors.line))
            Text(stringResource(R.string.card_last_donation, it.long()), color = Avis.colors.muted, style = MaterialTheme.typography.bodyMedium)
        }
        extras.forEach { ExtraRow(it, onOpen) }
    }
}

@Composable
internal fun ExtraRow(extra: Extra, onOpen: (Extra) -> Unit) {
    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(1.dp).background(Avis.colors.line))
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(extra) }.heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(extra.icon, null, tint = Avis.colors.accent)
        Text(stringResource(extra.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(AvisIcons.Next, null, tint = Avis.colors.muted)
    }
}

private fun AppointmentType.isDonation() = when (this) {
    AppointmentType.SCHEDULED, AppointmentType.APPROVED_FROM_PROPOSAL,
    AppointmentType.APPROVED_FROM_CONVOCATION, AppointmentType.APPROVED_FROM_WAITING_LIST,
    -> true
    else -> false
}

@Composable
private fun NextRow(appointment: Appointment, today: LocalDate, onAgenda: () -> Unit) {
    // `next()` restituisce solo voci con una data.
    val date = appointment.date ?: return
    // Con caratteri molto grandi il numero va sopra il testo, non di fianco.
    val stacked = LocalDensity.current.fontScale >= 1.5f
    val open = Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.card_next_open), onClick = onAgenda)
    val day: @Composable () -> Unit = {
        Text(date.dayOfMonth.toString(), color = Avis.colors.accent, style = MaterialTheme.typography.displayMedium)
    }
    val about: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ITALY)
            val month = date.month.getDisplayName(TextStyle.FULL, Locale.ITALY)
            val year = if (date > today.plusMonths(11)) " ${date.year}" else ""
            Text("$weekday, $month$year", style = MaterialTheme.typography.titleLarge)
            val what = listOfNotNull(
                appointment.time?.let { stringResource(R.string.card_at_time, it.short()) },
                appointment.activity?.midSentence(),
            ).joinToString(", ")
            if (what.isNotEmpty()) Text(what)
            appointment.place?.let { Text(it.titleCased(keepParticles = true), color = Avis.colors.muted) }
            val note = when (appointment.type) {
                AppointmentType.PROPOSAL -> R.string.card_type_proposal
                AppointmentType.WAITING_LIST -> R.string.card_type_waiting
                AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT -> R.string.card_type_convocation
                else -> null
            }
            note?.let { Text(stringResource(it), style = MaterialTheme.typography.titleSmall) }
        }
    }
    if (stacked) {
        Column(open, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            day()
            about(Modifier.fillMaxWidth())
        }
    } else {
        Row(open, horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            day()
            about(Modifier.weight(1f))
            Icon(AvisIcons.Next, null, tint = Avis.colors.muted)
        }
    }
}
