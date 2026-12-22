package dev.avisnet.next.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** La casella di ricerca sopra un elenco. [hint] dice cosa si cerca. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val style = MaterialTheme.typography.titleMedium.copy(color = Avis.colors.ink, fontWeight = FontWeight.Normal)
    BasicTextField(
        query,
        onQuery,
        modifier.fillMaxWidth(),
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(Avis.colors.accent),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    ) { inner ->
        Row(
            Modifier
                .background(Avis.colors.background, RoundedCornerShape(28.dp))
                .border(1.5.dp, Avis.colors.accent, RoundedCornerShape(28.dp))
                .heightIn(min = 56.dp)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(AvisIcons.Search, null, tint = Avis.colors.accent)
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(hint, color = Avis.colors.muted, style = style.copy(color = Avis.colors.muted))
                inner()
            }
        }
    }
}
