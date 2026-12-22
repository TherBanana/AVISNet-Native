package dev.avisnet.next.app.access

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.SideButton
import dev.avisnet.next.data.DataError

@Composable
internal fun LoginScreen(model: AccessModel) {
    val focus = LocalFocusManager.current
    val contactFocus = remember { FocusRequester() }
    val pinFocus = remember { FocusRequester() }
    var visible by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        focus.clearFocus()
        model.login()
        // Il primo campo sbagliato si riprende il fuoco, cosi' si vede.
        if (model.contactProblem != null) contactFocus.requestFocus() else if (model.pinProblem != null) pinFocus.requestFocus()
    }
    FormScreen(
        model.provinceName ?: stringResource(R.string.access_title),
        model::back,
        bottom = { NoPinPanel(model) },
    ) {
        ScreenTitle(stringResource(R.string.access_login_title))
        if (model.expired != null && model.province?.id == model.expired.id) {
            val server = (model.reason as? DataError.SessionExpired)?.serverMessage
            val explanation = stringResource(R.string.access_expired)
            InlineNotice(if (server == null) explanation else "$explanation\n$server", Modifier.padding(top = 16.dp))
        }
        Column(Modifier.padding(top = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            val allowed = model.allowed
            LabeledField(
                contactLabel(allowed),
                model.contact,
                model::editContact,
                model.contactProblem,
                KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = if (allowed.email) KeyboardType.Email else KeyboardType.Phone,
                    imeAction = ImeAction.Next,
                ),
                focus = contactFocus,
                readOnly = model.busy,
            )
            LabeledField(
                stringResource(R.string.access_pin),
                model.pin,
                model::editPin,
                model.pinProblem,
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                focus = pinFocus,
                actions = KeyboardActions(onDone = { submit() }),
                visual = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                readOnly = model.busy,
                trailing = {
                    IconButton(onClick = { visible = !visible }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            if (visible) AvisIcons.EyeOff else AvisIcons.Eye,
                            stringResource(if (visible) R.string.access_pin_hide else R.string.access_pin_show),
                            tint = Avis.colors.muted,
                        )
                    }
                },
            )
        }
        model.notice?.let { notice ->
            NoticeBox(notice, Modifier.padding(top = 18.dp))
            if (notice.offersNewPin) {
                SideButton(stringResource(R.string.access_ask_new_pin), model::openRequest, Modifier.padding(top = 10.dp).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(26.dp))
        MainButton(stringResource(R.string.access_login), submit, Modifier.fillMaxWidth(), busy = model.busy)
    }
    if (model.confirmChange) {
        AlertDialog(
            onDismissRequest = model::dismissChange,
            title = { Text(stringResource(R.string.access_change_title)) },
            text = { Text(stringResource(R.string.access_change_body)) },
            confirmButton = { TextButton(onClick = model::acceptChange) { Text(stringResource(R.string.access_change_confirm)) } },
            dismissButton = { TextButton(onClick = model::dismissChange) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun NoPinPanel(model: AccessModel) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Avis.colors.soft, RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = Gutter, end = Gutter, top = 26.dp, bottom = 24.dp),
    ) {
        Text(stringResource(R.string.access_no_pin), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.access_no_pin_body), Modifier.padding(top = 4.dp, bottom = 16.dp))
        SideButton(stringResource(R.string.access_ask_pin), model::openRequest, Modifier.fillMaxWidth(), enabled = !model.busy)
    }
}
