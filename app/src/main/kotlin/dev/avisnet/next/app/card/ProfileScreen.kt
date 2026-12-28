package dev.avisnet.next.app.card

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.BuildConfig
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.LogoutState
import dev.avisnet.next.app.R
import dev.avisnet.next.app.about.LinkRow
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.Tesserino

@Composable
fun ProfileScreen(model: DonorModel, logout: LogoutState, onLogout: () -> Unit, onOpen: (Extra) -> Unit, onAbout: () -> Unit, onBack: () -> Unit) {
    OnScreenStart(model) {
        model.card.ensure()
        model.menu.ensure()
    }
    val menu by model.menu.state.collectAsStateWithLifecycle()
    val card by model.card.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(stringResource(R.string.card_profile), onBack)
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            val height = maxHeight
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = height)
                    .padding(horizontal = Gutter, vertical = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Anche senza dati l'uscita qui sotto deve restare disponibile.
                Column {
                    val value = card.value
                    val error = card.error
                    when {
                        value != null -> {
                            if (error != null) InlineNotice(stringResource(R.string.stale_data, error.text().title), Modifier.padding(bottom = 12.dp))
                            Data(value)
                            menu.value?.let(::extrasOf).orEmpty().filter { it.inProfile }.forEach { ExtraRow(it, onOpen) }
                        }
                        error != null -> ErrorPanel(error, onRetry = model.card::refresh)
                        card.loaded -> Text(stringResource(R.string.card_not_found_title))
                        else -> Text(stringResource(R.string.loading), color = Avis.colors.muted)
                    }
                }
                Leave(logout, onAsk = { asking = true }, onRetry = onLogout, onAbout)
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.profile_logout_title)) },
            text = { Text(stringResource(R.string.profile_logout_body) + "\n\n" + stringResource(R.string.profile_notifications)) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    onLogout()
                }) { Text(stringResource(R.string.profile_logout)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Data(card: Tesserino) {
    val profile = card.profile
    val name = listOfNotNull(profile.person.firstName, profile.person.lastName).joinToString(" ") { it.titleCased() }
    ScreenTitle(name.ifEmpty { stringResource(R.string.card_donor) })
    Box(Modifier.height(22.dp))
    Entry(R.string.profile_birth, profile.person.birthDate?.long())
    Entry(R.string.profile_blood, bloodOf(profile.blood.group, profile.blood.rhFactor)?.long)
    Entry(R.string.profile_mobile, profile.contacts.mobilePhone)
    Entry(R.string.profile_email, profile.contacts.email)
    Entry(R.string.profile_ecg, profile.summary.lastEcgOn?.long())
    Entry(R.string.profile_exams, profile.summary.lastLabExamOn?.long())
    Entry(R.string.profile_avis, card.sectionName?.titleCased(keepParticles = true))
}

/** Una voce del profilo; assente se il server non ha detto niente. */
@Composable
private fun Entry(label: Int, value: String?) {
    if (value == null) return
    Box(Modifier.fillMaxWidth().height(1.dp).background(Avis.colors.line))
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 13.dp)) {
        Text(stringResource(label), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Leave(logout: LogoutState, onAsk: () -> Unit, onRetry: () -> Unit, onAbout: () -> Unit) {
    Column(Modifier.padding(top = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.profile_notifications), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        if (logout == LogoutState.FAILED) {
            InlineNotice(stringResource(R.string.profile_logout_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        when (logout) {
            LogoutState.IDLE -> SideButton(stringResource(R.string.profile_logout), onAsk, Modifier.fillMaxWidth())
            LogoutState.RUNNING -> MainButton(stringResource(R.string.profile_logout), {}, Modifier.fillMaxWidth(), busy = true)
            LogoutState.FAILED -> MainButton(stringResource(R.string.retry), onRetry, Modifier.fillMaxWidth())
        }
        LinkRow(stringResource(R.string.about_title), onClick = onAbout)
        Column {
            Text(stringResource(R.string.profile_unofficial), color = Avis.colors.muted, style = MaterialTheme.typography.labelSmall)
            Text(stringResource(R.string.profile_version, BuildConfig.VERSION_NAME), color = Avis.colors.muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}
