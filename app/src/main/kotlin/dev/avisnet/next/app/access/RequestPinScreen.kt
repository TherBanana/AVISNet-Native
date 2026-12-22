package dev.avisnet.next.app.access

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.ScreenTitle
import dev.avisnet.next.app.ui.TopRow

/** Mostra le barre di `gg/mm/aaaa` sopra le sole cifre. */
internal object DateSlashes : VisualTransformation {
    private val mapping = object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = offset + (if (offset > 2) 1 else 0) + (if (offset > 4) 1 else 0)

        override fun transformedToOriginal(offset: Int) = offset - (if (offset > 2) 1 else 0) - (if (offset > 5) 1 else 0)
    }

    override fun filter(text: AnnotatedString): TransformedText {
        val shown = buildString {
            text.forEachIndexed { i, c ->
                if (i == 2 || i == 4) append('/')
                append(c)
            }
        }
        return TransformedText(AnnotatedString(shown), mapping)
    }
}

@Composable
internal fun RequestPinScreen(model: AccessModel) {
    val focus = LocalFocusManager.current
    val fields = remember { List(RequestField.CONSENT.ordinal) { FocusRequester() } }
    val problems = model.requestProblems
    val submit = {
        focus.clearFocus()
        model.requestPin()
        model.requestProblems.keys.minOrNull()?.let { fields.getOrNull(it.ordinal)?.requestFocus() }
        Unit
    }
    FormScreen(
        model.provinceName ?: stringResource(R.string.access_title),
        model::back,
        bottom = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = Gutter, end = Gutter, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                model.notice?.let { NoticeBox(it) }
                MainButton(stringResource(R.string.access_send_pin), submit, Modifier.fillMaxWidth(), busy = model.busy)
            }
        },
    ) {
        ScreenTitle(stringResource(R.string.access_request_title))
        Text(stringResource(R.string.access_request_body), Modifier.padding(top = 8.dp), color = Avis.colors.muted)
        Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val name = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false, imeAction = ImeAction.Next)
            LabeledField(
                stringResource(R.string.access_first_name), model.firstName, model::editFirstName,
                problems[RequestField.FIRST_NAME], name, focus = fields[0], readOnly = model.busy,
            )
            LabeledField(
                stringResource(R.string.access_last_name), model.lastName, model::editLastName,
                problems[RequestField.LAST_NAME], name, focus = fields[1], readOnly = model.busy,
            )
            LabeledField(
                stringResource(R.string.access_birth), model.birthDigits, model::editBirth, problems[RequestField.BIRTH],
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                focus = fields[2], visual = DateSlashes, hint = stringResource(R.string.access_birth_hint), readOnly = model.busy,
            )
            val allowed = model.allowed
            LabeledField(
                contactLabel(allowed), model.sendTo, model::editSendTo, problems[RequestField.CONTACT],
                KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = if (allowed.email) KeyboardType.Email else KeyboardType.Phone,
                    imeAction = ImeAction.Done,
                ),
                focus = fields[3], actions = KeyboardActions(onDone = { focus.clearFocus() }), readOnly = model.busy,
            )
        }
        Row(
            Modifier
                .padding(top = 14.dp)
                .fillMaxWidth()
                .toggleable(model.consent, enabled = !model.busy, role = Role.Checkbox, onValueChange = model::editConsent)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(model.consent, onCheckedChange = null)
            Text(stringResource(R.string.access_consent), Modifier.weight(1f))
        }
        problems[RequestField.CONSENT]?.let { FieldMessage(fieldError(it)) }
        if (model.privacy != null) {
            TextButton(onClick = model::openPrivacy, enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.access_read_privacy))
            }
        }
    }
}

/** L'informativa della provincia, come testo semplice. */
@Composable
internal fun PrivacyScreen(statement: String, onBack: () -> Unit) {
    val title = stringResource(R.string.access_privacy_title)
    Column(Modifier.fillMaxSize().background(Avis.colors.background)) {
        TopRow(title, onBack)
        LazyColumn(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentPadding = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues(),
        ) {
            items(statement.split("\n\n")) { Text(it, Modifier.padding(horizontal = Gutter, vertical = 8.dp)) }
        }
    }
}
