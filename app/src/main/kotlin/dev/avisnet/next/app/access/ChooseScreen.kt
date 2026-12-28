package dev.avisnet.next.app.access

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.Gutter
import dev.avisnet.next.app.ui.InlineNotice
import dev.avisnet.next.app.ui.LightStatusIcons
import dev.avisnet.next.app.ui.SearchField
import dev.avisnet.next.app.ui.text
import dev.avisnet.next.data.DataError
import dev.avisnet.next.protocol.Province

@Composable
internal fun ChooseScreen(model: AccessModel, onAbout: () -> Unit) {
    val load by model.provinces.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.provinces.ensure() }
    val error = load.error
    if (error != null && error.blocks) {
        BlockScreen(error, busy = false, onRetry = model.provinces::refresh, onAbout = onAbout)
        return
    }
    val all = load.value?.info?.provinces
    val shown = all?.let { searchProvinces(it, model.query) }.orEmpty()
    val sides = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = Gutter)
    BoxWithConstraints(Modifier.fillMaxSize().background(Avis.colors.background).imePadding()) {
        // Con la tastiera aperta la testata si stringe e lascia posto ai risultati.
        val header = min(maxHeight * 0.36f, 300.dp)
        val list = rememberLazyListState()
        val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val fieldEnd = with(LocalDensity.current) { (statusBar + SearchOverlap).roundToPx() }
        val underStatusBar by remember(fieldEnd) {
            derivedStateOf {
                val top = list.layoutInfo.visibleItemsInfo.firstOrNull()
                top == null || (top.index == 0 && top.offset + top.size > fieldEnd)
            }
        }
        if (underStatusBar) LightStatusIcons()
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            item(key = "header") { Header(header, model.query, { model.query = it }) }
            if (model.expired == null && model.reason is DataError.SessionExpired) {
                item(key = "expired") { InlineNotice(stringResource(R.string.access_expired), sides.padding(top = 12.dp)) }
            }
            if (error != null && all != null) {
                item(key = "stale") {
                    InlineNotice(stringResource(R.string.stale_data, error.text().body), sides.padding(top = 12.dp))
                }
            }
            when {
                all == null && error != null -> item(key = "error") { ErrorPanel(error, model.provinces::refresh) }
                all == null -> item(key = "loading") { Spinner(Modifier.fillMaxWidth().padding(40.dp).wrapContentSize()) }
                shown.isEmpty() -> item(key = "empty") {
                    Text(stringResource(R.string.access_no_match), sides.padding(vertical = 20.dp), color = Avis.colors.muted)
                }
                // Senza chiave: l'elenco e' remoto e un id ripetuto farebbe cadere la schermata.
                else -> items(shown) { province ->
                    Column(sides) {
                        ProvinceRow(province, model.picking == province.id, enabled = model.picking == null) { model.pick(province) }
                        model.pickFailure?.takeIf { it.first == province.id }?.let { PickError(it.second) }
                        HorizontalDivider(color = Avis.colors.line)
                    }
                }
            }
            if (all != null) {
                item(key = "hint") {
                    Text(
                        stringResource(R.string.access_choose_hint),
                        sides.padding(top = 20.dp),
                        color = Avis.colors.muted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item(key = "about") {
                Box(sides.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp), Alignment.Center) {
                    TextButton(onAbout) { Text(stringResource(R.string.about_title)) }
                }
            }
        }
        if (!underStatusBar) Box(Modifier.fillMaxWidth().height(statusBar).background(Avis.colors.background))
    }
}

/** Quanto la ricerca sporge sotto il campo blu. */
private val SearchOverlap = 28.dp

@Composable
private fun Header(minHeight: Dp, query: String, onQuery: (String) -> Unit) {
    Box {
        Box(
            Modifier
                .padding(bottom = SearchOverlap)
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = 36.dp, bottomEnd = 36.dp))
                .background(Avis.colors.field)
                .clipToBounds(),
        ) {
            Box(Modifier.matchParentSize()) {
                Drop(Avis.colors.drop, Modifier.align(Alignment.TopEnd).offset(x = 96.dp, y = 28.dp).width(300.dp), glint = true)
            }
            Box(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = minHeight), Alignment.BottomStart) {
                Text(
                    stringResource(R.string.access_choose_title),
                    Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(start = Gutter, end = Gutter, top = 24.dp, bottom = 60.dp)
                        .semantics { heading() },
                    color = Avis.colors.onField,
                    style = MaterialTheme.typography.headlineLarge.copy(fontSize = 44.sp, lineHeight = 46.sp),
                )
            }
        }
        SearchField(
            query,
            onQuery,
            stringResource(R.string.access_search),
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = Gutter),
        )
    }
}

@Composable
private fun ProvinceRow(province: Province, checking: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 62.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(province.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold))
        if (checking) Spinner(Modifier.size(22.dp)) else Icon(AvisIcons.Next, null, Modifier.size(22.dp), tint = Avis.colors.muted)
    }
}

@Composable
private fun PickError(error: DataError) {
    val text = error.text()
    InlineNotice("${text.title}. ${text.body}", Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
}
