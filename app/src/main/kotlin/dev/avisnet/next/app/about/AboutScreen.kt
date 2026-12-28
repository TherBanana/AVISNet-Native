package dev.avisnet.next.app.about

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.avisnet.next.app.BuildConfig
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SectionTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.app.ui.TopRow
import kotlinx.coroutines.launch

/** Gli indirizzi pubblici del progetto. */
object AppLinks {
    const val LATEST_RELEASE = "https://api.github.com/repos/TherBanana/AVISNet-Native/releases/latest"
    const val AUTHOR = "https://github.com/TherBanana"
    const val SOURCE = "https://github.com/TherBanana/AVISNet-Native"
    const val ISSUES = "$SOURCE/issues/new/choose"
    const val LICENSE = "$SOURCE/blob/main/LICENSE"
    const val DOCS = "https://therbanana.github.io/AVISNet-Native/"
    const val PRIVACY = "${DOCS}sicurezza-privacy/"

    fun release(version: String) = "$SOURCE/releases/tag/v$version"
}

/** Chi ha fatto l'app, dove trovarla e se ce n'e' una piu' recente. Non dipende dall'accesso. */
@Composable
fun AboutScreen(updates: UpdateCheck, onBack: () -> Unit) {
    val context = LocalContext.current
    var noApp by rememberSaveable { mutableStateOf(false) }
    val open = { address: String ->
        noApp = try {
            context.startActivity(Intent(Intent.ACTION_VIEW, address.toUri()))
            false
        } catch (_: ActivityNotFoundException) {
            true
        }
    }
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(stringResource(R.string.about_title), onBack)
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Gutter, vertical = 8.dp),
        ) {
            ScreenTitle(stringResource(R.string.app_name))
            Text(stringResource(R.string.profile_version, BuildConfig.VERSION_NAME), color = Avis.colors.muted)
            Text(stringResource(R.string.profile_unofficial), Modifier.padding(top = 12.dp, bottom = 24.dp))
            if (noApp) {
                InlineNotice(stringResource(R.string.about_no_browser), Modifier.padding(bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }
            Updates(updates, open)
            SectionTitle(stringResource(R.string.about_project), Modifier.padding(top = 32.dp, bottom = 8.dp))
            LinkRow(stringResource(R.string.about_author), stringResource(R.string.about_author_name)) { open(AppLinks.AUTHOR) }
            LinkRow(stringResource(R.string.about_source)) { open(AppLinks.SOURCE) }
            LinkRow(stringResource(R.string.about_docs)) { open(AppLinks.DOCS) }
            LinkRow(stringResource(R.string.about_issues), stringResource(R.string.about_issues_public)) { open(AppLinks.ISSUES) }
            LinkRow(stringResource(R.string.about_privacy)) { open(AppLinks.PRIVACY) }
            LinkRow(stringResource(R.string.about_license), stringResource(R.string.about_license_name)) { open(AppLinks.LICENSE) }
            Text(
                stringResource(R.string.about_components),
                Modifier.padding(top = 20.dp, bottom = 16.dp),
                color = Avis.colors.muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Updates(updates: UpdateCheck, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val check: () -> Unit = { scope.launch { updates.check() } }
    val release = updates.available
    // Letta qui, la novita' non si annuncia piu' con la finestra.
    LaunchedEffect(release) { updates.markTold() }
    SectionTitle(stringResource(R.string.updates_title))
    val outcome = when {
        updates.busy -> null
        updates.succeeded == false -> stringResource(R.string.updates_failed)
        release != null -> stringResource(R.string.updates_available, release.version)
        updates.succeeded == true -> stringResource(R.string.updates_none)
        else -> null
    }
    if (outcome != null) InlineNotice(outcome, Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
    if (release != null) {
        if (release.notes.isNotEmpty()) Text(release.notes, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium)
        MainButton(stringResource(R.string.updates_open), { open(AppLinks.release(release.version)) }, Modifier.fillMaxWidth().padding(top = 16.dp))
    }
    SideButton(
        stringResource(if (updates.busy) R.string.updates_checking else R.string.updates_check),
        check,
        Modifier.fillMaxWidth().padding(top = 12.dp),
        enabled = !updates.busy,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(min = 56.dp)
            .toggleable(updates.automatic, role = Role.Switch) { on ->
                updates.changeAutomatic(on)
                if (on) check()
            }
            .padding(vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.updates_automatic), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.updates_how), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(updates.automatic, onCheckedChange = null)
    }
}

@Composable
internal fun LinkRow(title: String, detail: String? = null, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Avis.colors.line))
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(vertical = 8.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(AvisIcons.Next, null, tint = Avis.colors.muted)
    }
}
