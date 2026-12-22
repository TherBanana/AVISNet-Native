package dev.avisnet.next.app.access

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.TopRow
import dev.avisnet.next.app.ui.text

/**
 * La struttura di accesso e richiesta del PIN: freccia e titolo piccolo, contenuto scorrevole, [bottom] appoggiato in
 * fondo quando c'e' spazio. Con la tastiera aperta scorre tutto.
 */
@Composable
internal fun FormScreen(title: String, onBack: () -> Unit, bottom: @Composable () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Avis.colors.background).imePadding()) {
        TopRow(title, onBack)
        BoxWithConstraints(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(start = Gutter, end = Gutter, top = 12.dp, bottom = 24.dp),
                ) { content() }
                bottom()
            }
        }
    }
}

/**
 * Un campo con l'etichetta sopra. L'etichetta sta nella decorazione, cosi' fa parte del nodo del campo per i lettori di
 * schermo. L'autocompilazione e' spenta: sono dati personali e PIN.
 */
@Composable
internal fun LabeledField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    problem: FieldError?,
    keyboard: KeyboardOptions,
    modifier: Modifier = Modifier,
    focus: FocusRequester = remember { FocusRequester() },
    actions: KeyboardActions = KeyboardActions.Default,
    visual: VisualTransformation = VisualTransformation.None,
    hint: String? = null,
    readOnly: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val message = problem?.let { fieldError(it) }
    val colors = Avis.colors
    val style = MaterialTheme.typography.titleLarge.copy(color = colors.ink, fontWeight = FontWeight.Normal, fontSize = 18.sp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicTextField(
            value,
            onChange,
            Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDataType = ContentDataType.None
                    if (message != null) error(message)
                },
            readOnly = readOnly,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = keyboard,
            keyboardActions = actions,
            visualTransformation = visual,
        ) { inner ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                val strong = focused || message != null
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(
                            if (strong) 2.5.dp else 1.5.dp,
                            if (message != null) colors.ink else if (focused) colors.accent else colors.outline,
                            RoundedCornerShape(18.dp),
                        )
                        .heightIn(min = 58.dp)
                        .padding(start = 18.dp, end = if (trailing == null) 18.dp else 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        if (value.isEmpty() && hint != null) Text(hint, style = style.copy(color = colors.muted))
                        inner()
                    }
                    trailing?.invoke()
                }
            }
        }
        if (message != null) FieldMessage(message)
    }
}

/** Un errore accanto al suo campo, annunciato. Niente rosso: e' riservato alle donazioni. */
@Composable
internal fun FieldMessage(message: String) {
    Text(
        message,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = Avis.colors.ink,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
internal fun fieldError(problem: FieldError): String = stringResource(
    when (problem) {
        FieldError.CONTACT_MISSING -> R.string.access_error_contact_missing
        FieldError.EMAIL_INVALID -> R.string.access_error_email
        FieldError.PHONE_INVALID -> R.string.access_error_phone
        FieldError.USE_PHONE -> R.string.access_error_use_phone
        FieldError.USE_EMAIL -> R.string.access_error_use_email
        FieldError.PIN_MISSING -> R.string.access_error_pin
        FieldError.NAME_MISSING -> R.string.access_error_first_name
        FieldError.SURNAME_MISSING -> R.string.access_error_last_name
        FieldError.DATE_INVALID -> R.string.access_error_birth
        FieldError.CONSENT_MISSING -> R.string.access_error_consent
    },
)

@Composable
internal fun NoticeBox(notice: Notice, modifier: Modifier = Modifier) {
    val text = when (notice) {
        Notice.PinSent -> stringResource(R.string.access_pin_sent)
        is Notice.Rejected -> notice.serverText ?: stringResource(R.string.access_rejected)
        Notice.Unsure -> stringResource(R.string.access_unsure)
        Notice.Unknown -> stringResource(R.string.access_unknown)
        Notice.Cancelled -> stringResource(R.string.access_cancelled)
        Notice.PinUnsure -> stringResource(R.string.access_pin_unsure)
        is Notice.Failed -> notice.error.text().body
    }
    InlineNotice(text, modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** Cellulare, e-mail o entrambi, secondo cio' che la provincia sa fare. */
@Composable
internal fun contactLabel(allowed: Channels): String = stringResource(
    when {
        !allowed.email -> R.string.access_contact_phone
        !allowed.sms -> R.string.access_contact_email
        else -> R.string.access_contact_both
    },
)
