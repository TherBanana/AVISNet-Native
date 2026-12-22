package dev.avisnet.next.app.notices

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.protocol.MobileNotification

/** "Avvisami sul telefono": il permesso di Android si chiede solo qui, quando il donatore lo accende. */
@Composable
internal fun AlertSwitch(alerts: NoticeAlerts, shown: List<MobileNotification>?) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(alerts.allowed) }
    var refused by remember { mutableStateOf(false) }
    // Si puo' tornare dalle impostazioni di Android.
    OnScreenStart(alerts) {
        allowed = alerts.allowed
        if (allowed) refused = false
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = alerts.allowed
        if (allowed) alerts.turnOn(shown) else refused = true
    }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(alerts.on && allowed, role = Role.Switch) { on ->
                    when {
                        !on -> alerts.turnOff()
                        alerts.allowed -> alerts.turnOn(shown)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> ask.launch(AndroidAlerts.PERMISSION)
                        else -> refused = true
                    }
                }
                .padding(vertical = 8.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.alerts_switch), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.alerts_how), color = Avis.colors.muted, style = MaterialTheme.typography.bodySmall)
            }
            Switch(alerts.on && allowed, onCheckedChange = null)
        }
        if (!allowed && (refused || alerts.on)) {
            InlineNotice(stringResource(R.string.alerts_blocked), Modifier.padding(top = 8.dp))
            SideButton(stringResource(R.string.alerts_settings), { context.openNotificationSettings() }, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
}

private fun Context.openNotificationSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    } catch (_: ActivityNotFoundException) {
        // Un telefono senza questa pagina: resta il testo che dice dove andare.
    }
}
