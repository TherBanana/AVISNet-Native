package dev.avisnet.next.app.choices

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.card.sentenceCased
import dev.avisnet.next.app.card.titleCased
import dev.avisnet.next.app.records.Line
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.SectionTitle
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.ChoiceRules
import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.DonorProfile
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun ChoicesScreen(model: DonorModel, onBack: () -> Unit) = Page(R.string.choices_title, availability = false, model, onBack) { profile, rules, ready ->
    val choices = profile.choices
    val changes = model.choices
    if (rules.paperReport) {
        Flag(R.string.choice_paper_report, choices.sendReport, rules.editPaperReport && changes.enabled, ready) { changes.ask(Change.PaperReport(it)) }
    }
    if (rules.waivesMerits) {
        Flag(R.string.choice_waives_merits, choices.waivesMerits, rules.editWaivesMerits && changes.enabled, ready) { changes.ask(Change.WaiveMerits(it)) }
    }
    if (rules.waivesReimbursement) Fact(R.string.choice_waives_reimbursement, yesNo(choices.waivesReimbursement))
    if (rules.newsletter) {
        Fact(R.string.choice_newsletter_privacy, yesNo(choices.newsletterPrivacy))
        Fact(R.string.choice_newsletter_mode, choices.newsletterMode?.sentenceCased() ?: stringResource(R.string.choice_missing))
    }
    if (rules.meritsPrivacy) Fact(R.string.choice_merits_privacy, yesNo(choices.meritsPrivacy))
    if (rules.dataPrivacy) Fact(R.string.choice_data_privacy, yesNo(choices.personalDataPrivacy))
    Line()
    val readOnly = rules.waivesReimbursement || rules.newsletter || rules.meritsPrivacy || rules.dataPrivacy ||
        (rules.paperReport && !rules.editPaperReport) || (rules.waivesMerits && !rules.editWaivesMerits)
    if (readOnly) Hint(R.string.choice_ask_section)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AvailabilityScreen(model: DonorModel, onBack: () -> Unit) {
    val changes = model.choices
    var leaving by rememberSaveable { mutableStateOf(false) }
    val card by model.card.state.collectAsStateWithLifecycle()
    val now = card.value?.profile?.availability
    val changed = now != null && (changes.daysOver(now.days) != now.days || (changes.contact ?: now.convocationType) != now.convocationType)
    val back = { if (changed && !changes.sending) leaving = true else onBack() }
    Page(R.string.availability_title, availability = true, model, back) { profile, rules, ready ->
        val availability = profile.availability
        val days = changes.daysOver(availability.days)
        val contact = changes.contact ?: availability.convocationType
        // Il server vuole sempre anche il contatto: se non lo si conosce e non si puo' scegliere, non si inventa.
        val editDays = rules.editDays && changes.enabled && (contact != null || rules.editContact)
        val editContact = rules.editContact && changes.enabled

        SectionTitle(stringResource(R.string.availability_days), Modifier.padding(top = 8.dp, bottom = 8.dp))
        if (editDays) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.entries.forEach { day ->
                    FilterChip(
                        selected = day in days,
                        onClick = { changes.setDay(day, day !in days) },
                        label = { Text(day.italian().replaceFirstChar { it.uppercase() }, Modifier.padding(vertical = 10.dp)) },
                        enabled = ready,
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Avis.colors.field, selectedLabelColor = Avis.colors.onField),
                    )
                }
            }
        } else {
            Text(daysText(days), style = MaterialTheme.typography.titleMedium)
        }

        SectionTitle(stringResource(R.string.availability_contact), Modifier.padding(top = 26.dp, bottom = 8.dp))
        if (editContact) {
            Column(Modifier.selectableGroup()) {
                ConvocationType.entries.forEach { type ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(type == contact, enabled = ready, role = Role.RadioButton) { changes.choose(type) },
                        Arrangement.spacedBy(12.dp),
                        Alignment.CenterVertically,
                    ) {
                        RadioButton(type == contact, onClick = null)
                        Text(stringResource(type.label))
                    }
                }
            }
        } else {
            val known = availability.convocationDescription?.sentenceCased() ?: contact?.let { stringResource(it.label) }
            Text(known ?: stringResource(R.string.choice_missing), style = MaterialTheme.typography.titleMedium)
        }
        (availability.preferredCollectionPoint ?: availability.collectionPoint)?.let {
            SectionTitle(stringResource(R.string.availability_place), Modifier.padding(top = 26.dp, bottom = 8.dp))
            Text(it.titleCased(keepParticles = true), style = MaterialTheme.typography.titleMedium)
        }
        availability.organizedGroup?.let {
            SectionTitle(stringResource(R.string.availability_group), Modifier.padding(top = 26.dp, bottom = 8.dp))
            Text(it.titleCased(keepParticles = true), style = MaterialTheme.typography.titleMedium)
        }

        if (editDays || editContact) {
            if (contact == null) Hint(R.string.availability_pick_contact)
            MainButton(
                stringResource(R.string.save),
                { if (contact != null) changes.ask(Change.Availability(days, contact)) },
                Modifier.fillMaxWidth().padding(top = 26.dp),
                enabled = ready && changed && contact != null,
                busy = changes.sending,
            )
        }
        if (!rules.editDays || !rules.editContact) Hint(R.string.choice_ask_section)
    }
    if (leaving && changed) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.availability_leave_title)) },
            text = { Text(stringResource(R.string.availability_leave_body)) },
            confirmButton = {
                TextButton({
                    leaving = false
                    onBack()
                }) { Text(stringResource(R.string.availability_leave)) }
            },
            dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.availability_stay)) } },
        )
    }
}

/**
 * Il telaio delle due pagine. Il profilo si rilegge entrando: ogni modifica parte da li', e [content] riceve `ready` solo con
 * un profilo appena letto e nessun invio in corso.
 */
@Composable
private fun Page(title: Int, availability: Boolean, model: DonorModel, onBack: () -> Unit, content: @Composable ColumnScope.(DonorProfile, ChoiceRules, ready: Boolean) -> Unit) {
    val changes = model.choices
    val scroll = rememberScrollState()
    val outcome = changes.outcomeFor(availability)
    // Una conferma rimasta aperta (dietro il blocco, o per ore) mostra valori vecchi: si riparte dal profilo riletto.
    LaunchedEffect(model) {
        changes.dismiss()
        model.card.refresh()
    }
    // "Salva" sta in fondo, l'esito in cima.
    LaunchedEffect(outcome) { if (outcome != null) scroll.animateScrollTo(0) }
    OnScreenStart(model) {
        model.card.ensure()
        model.menu.ensure()
    }
    val card by model.card.state.collectAsStateWithLifecycle()
    val menu by model.menu.state.collectAsStateWithLifecycle()
    val ready = card.value != null && menu.value != null && card.error == null && menu.error == null && !card.loading && !changes.sending
    LaunchedEffect(card, ready) { card.value?.profile?.takeIf { ready }?.let(changes::settle) }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(stringResource(title), onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(start = Gutter, end = Gutter, bottom = Gutter),
        ) {
            val profile = card.value?.profile
            val rules = menu.value?.choices
            val error = card.error ?: menu.error
            when {
                profile != null && rules != null -> {
                    if (error != null) {
                        InlineNotice(stringResource(R.string.stale_data, error.text().title), Modifier.padding(bottom = 6.dp))
                        TextButton({
                            model.card.refresh()
                            if (menu.error != null) model.menu.refresh()
                        }) { Text(stringResource(R.string.retry)) }
                    }
                    outcome?.let { InlineNotice(it.text(), Modifier.padding(bottom = 14.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
                    if (!changes.enabled) InlineNotice(stringResource(R.string.choice_off), Modifier.padding(bottom = 14.dp))
                    content(profile, rules, ready)
                }
                error != null -> ErrorPanel(error, onRetry = {
                    model.card.refresh()
                    model.menu.refresh()
                })
                card.loaded && profile == null -> Text(stringResource(R.string.card_not_found_title))
                else -> Text(stringResource(R.string.loading), Modifier.padding(vertical = 24.dp), color = Avis.colors.muted)
            }
        }
    }
    changes.asking?.let { Confirm(it, changes, ready) }
}

/** L'unico posto da cui parte una modifica: il riepilogo e il suo pulsante. */
@Composable
private fun Confirm(change: Change, changes: ChoicesModel, ready: Boolean) {
    val (title, body) = when (change) {
        is Change.Availability -> stringResource(R.string.availability_confirm_title) to
            stringResource(R.string.availability_confirm_body, daysText(change.days), stringResource(change.contact.label))
        is Change.PaperReport ->
            if (change.on) {
                stringResource(R.string.confirm_paper_on_title) to stringResource(R.string.confirm_paper_on_body)
            } else {
                stringResource(R.string.confirm_paper_off_title) to stringResource(R.string.confirm_paper_off_body)
            }
        is Change.WaiveMerits ->
            if (change.on) {
                stringResource(R.string.confirm_waive_on_title) to stringResource(R.string.confirm_waive_on_body)
            } else {
                stringResource(R.string.confirm_waive_off_title) to stringResource(R.string.confirm_waive_off_body)
            }
    }
    AlertDialog(
        onDismissRequest = changes::dismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(changes::sendChange, enabled = ready) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(changes::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Outcome.text(): String = when (this) {
    Outcome.Saved -> stringResource(R.string.outcome_saved)
    Outcome.Sent -> stringResource(R.string.outcome_sent)
    Outcome.NotSaved -> stringResource(R.string.outcome_not_saved)
    Outcome.Unknown -> stringResource(R.string.outcome_unknown)
    is Outcome.Refused -> text ?: stringResource(R.string.outcome_refused)
    Outcome.NotAllowed -> stringResource(R.string.outcome_not_allowed)
}

@Composable
private fun Flag(label: Int, on: Boolean, editable: Boolean, ready: Boolean, onChange: (Boolean) -> Unit) {
    if (!editable) return Fact(label, yesNo(on))
    Line()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled = ready, role = Role.Switch, onValueChange = onChange).padding(vertical = 13.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(on, onCheckedChange = null, enabled = ready)
    }
}

@Composable
private fun Fact(label: Int, value: String) {
    Line()
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 13.dp)) {
        Text(stringResource(label), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Hint(text: Int) = Text(stringResource(text), Modifier.padding(top = 18.dp), color = Avis.colors.muted, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun yesNo(on: Boolean) = stringResource(if (on) R.string.yes else R.string.no)

@Composable
private fun daysText(days: Set<DayOfWeek>): String =
    if (days.isEmpty()) stringResource(R.string.availability_no_day) else days.sorted().joinToString(", ") { it.italian() }.replaceFirstChar { it.uppercase() }

private fun DayOfWeek.italian(): String = getDisplayName(TextStyle.FULL, Locale.ITALIAN)

private val ConvocationType.label: Int
    get() = when (this) {
        ConvocationType.PHONE_BOOK -> R.string.contact_phone
        ConvocationType.EMAIL -> R.string.contact_email
        ConvocationType.LETTER -> R.string.contact_letter
        ConvocationType.LABELS -> R.string.contact_labels
        ConvocationType.SMS -> R.string.contact_sms
        ConvocationType.MOBILE -> R.string.contact_mobile
    }
