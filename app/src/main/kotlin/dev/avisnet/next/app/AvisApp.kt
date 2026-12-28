package dev.avisnet.next.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.avisnet.next.app.about.AboutScreen
import dev.avisnet.next.app.about.Release
import dev.avisnet.next.app.access.AccessFlow
import dev.avisnet.next.app.agenda.AgendaScreen
import dev.avisnet.next.app.booking.BookingScreen
import dev.avisnet.next.app.booking.DonateRed
import dev.avisnet.next.app.card.CardScreen
import dev.avisnet.next.app.card.CodeScreen
import dev.avisnet.next.app.card.Extra
import dev.avisnet.next.app.card.HistoryScreen
import dev.avisnet.next.app.card.ProfileScreen
import dev.avisnet.next.app.choices.AvailabilityScreen
import dev.avisnet.next.app.choices.ChoicesScreen
import dev.avisnet.next.app.exams.ExamsScreen
import dev.avisnet.next.app.forms.FormsScreen
import dev.avisnet.next.app.lock.LockScreen
import dev.avisnet.next.app.lock.Unlock
import dev.avisnet.next.app.notices.NoticesScreen
import dev.avisnet.next.app.records.MeritsScreen
import dev.avisnet.next.app.records.SectionScreen
import dev.avisnet.next.app.records.SuspensionsScreen
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.Drop
import dev.avisnet.next.protocol.BookingKind

private object Route {
    const val CARD = "card"
    const val AGENDA = "agenda"
    const val NOTICES = "notices"
    const val CODE = "code"
    const val HISTORY = "history"
    const val PROFILE = "profile"
    const val EXAMS = "exams"
    const val SUSPENSIONS = "suspensions"
    const val MERITS = "merits"
    const val SECTION = "section"
    const val FORMS = "forms"
    const val CHOICES = "choices"
    const val AVAILABILITY = "availability"
    const val BOOKING = "booking"
    const val ABOUT = "about"
}

private enum class Tab(val route: String, val label: Int, val icon: ImageVector) {
    CARD(Route.CARD, R.string.tab_card, AvisIcons.Card),
    AGENDA(Route.AGENDA, R.string.tab_agenda, AvisIcons.Calendar),
    NOTICES(Route.NOTICES, R.string.tab_notices, AvisIcons.Bell),
}

@Composable
fun AvisApp(model: AppModel, unlock: Unlock) {
    val root by model.root.collectAsStateWithLifecycle()
    when (val now = root) {
        Root.Starting -> Box(Modifier.fillMaxSize(), Alignment.Center) { Drop(Avis.colors.drop, Modifier.width(88.dp), glint = true) }
        is Root.SignedOut -> key(now) {
            var about by rememberSaveable { mutableStateOf(false) }
            BackHandler(about) { about = false }
            if (about) AboutScreen(model.updates, onBack = { about = false }) else AccessFlow(now.access, onAbout = { about = true })
        }
        // La chiave ricrea la navigazione a ogni sessione: niente schermate di un account in quello dopo.
        is Root.SignedIn -> key(now) {
            // Bloccata, le schermate non esistono proprio (nemmeno per TalkBack); il posto dove si era resta segnato.
            val held = rememberSaveableStateHolder()
            if (model.locked) LockScreen(model::unlocked, unlock) else held.SaveableStateProvider("donor") { SignedIn(model, now.donor) }
        }
    }
}

@Composable
private fun SignedIn(model: AppModel, donor: DonorModel) {
    val logout by model.logoutState.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    Scaffold(
        containerColor = Avis.colors.background,
        bottomBar = {
            if (Tab.entries.any { it.route == route }) Tabs(route, { nav.toTab(it) }, onDonate = {
                donor.booking.start()
                nav.open(Route.BOOKING)
            })
        },
    ) { padding ->
        NavHost(nav, startDestination = Route.CARD) {
            composable(Route.CARD) {
                CardScreen(
                    donor,
                    padding,
                    onCode = { nav.open(Route.CODE) },
                    onHistory = { nav.open(Route.HISTORY) },
                    onProfile = { nav.open(Route.PROFILE) },
                    onAgenda = { nav.toTab(Route.AGENDA) },
                    onOpen = {
                        if (it == Extra.BOOK_EXAMS) donor.booking.start(BookingKind.EXAMS)
                        nav.open(it.route)
                    },
                )
            }
            composable(Route.AGENDA) {
                AgendaScreen(donor, padding, onManage = {
                    donor.booking.manage(it)
                    nav.open(Route.BOOKING)
                })
            }
            composable(Route.NOTICES) { NoticesScreen(donor, padding, onOpen = { nav.open(it.route) }) }
            composable(Route.CODE) { CodeScreen(donor, onClose = { nav.popBackStack(Route.CODE, inclusive = true) }) }
            composable(Route.HISTORY) { HistoryScreen(donor, onBack = { nav.popBackStack(Route.HISTORY, inclusive = true) }) }
            composable(Route.EXAMS) {
                ExamsScreen(donor, onBack = { nav.popBackStack(Route.EXAMS, inclusive = true) })
            }
            composable(Route.SUSPENSIONS) { SuspensionsScreen(donor, onBack = { nav.popBackStack(Route.SUSPENSIONS, inclusive = true) }) }
            composable(Route.MERITS) { MeritsScreen(donor, onBack = { nav.popBackStack(Route.MERITS, inclusive = true) }) }
            composable(Route.SECTION) { SectionScreen(donor, onBack = { nav.popBackStack(Route.SECTION, inclusive = true) }) }
            composable(Route.FORMS) {
                FormsScreen(donor, onBack = {
                    donor.forms.leave()
                    nav.popBackStack(Route.FORMS, inclusive = true)
                })
            }
            composable(Route.CHOICES) {
                ChoicesScreen(donor, onBack = {
                    donor.choices.leave()
                    nav.popBackStack(Route.CHOICES, inclusive = true)
                })
            }
            composable(Route.AVAILABILITY) {
                AvailabilityScreen(donor, onBack = {
                    donor.choices.leave()
                    nav.popBackStack(Route.AVAILABILITY, inclusive = true)
                })
            }
            composable(Route.BOOKING) {
                BookingScreen(
                    donor.booking,
                    onClose = { nav.popBackStack(Route.BOOKING, inclusive = true) },
                    onAgenda = {
                        donor.booking.refreshAgenda()
                        nav.popBackStack(Route.BOOKING, inclusive = true)
                        nav.toTab(Route.AGENDA)
                    },
                )
            }
            composable(Route.PROFILE) { ProfileScreen(donor, logout, model::logout, onOpen = { nav.open(it.route) }, onAbout = { nav.open(Route.ABOUT) }, onBack = { nav.popBackStack(Route.PROFILE, inclusive = true) }) }
            composable(Route.ABOUT) { AboutScreen(model.updates, onBack = { nav.popBackStack(Route.ABOUT, inclusive = true) }) }
        }
        // Solo sulla Tessera: non deve interrompere una prenotazione.
        val release = model.updates.toTell
        if (release != null && route == Route.CARD) {
            NewVersion(release, onLater = model.updates::markTold, onSee = { nav.open(Route.ABOUT) })
        }
        // Dopo NavHost: serve il grafo. Prima dell'invio senza esito, che resta davanti.
        LaunchedEffect(model.openNotices) {
            if (model.openNotices) {
                model.openNotices = false
                donor.choices.leave()
                donor.forms.leave()
                donor.notices.refresh()
                nav.toTab(Route.NOTICES, restore = false)
            }
        }
        // Un invio rimasto senza esito si dice subito, non al prossimo "Dona".
        LaunchedEffect(donor) {
            if (donor.booking.announce()) {
                donor.booking.resume()
                nav.open(Route.BOOKING)
            }
        }
    }
}

@Composable
private fun NewVersion(release: Release, onLater: () -> Unit, onSee: () -> Unit) = AlertDialog(
    onDismissRequest = onLater,
    title = { Text(stringResource(R.string.updates_dialog_title)) },
    text = { Text(stringResource(R.string.updates_available, release.version)) },
    confirmButton = {
        TextButton(onClick = {
            onLater()
            onSee()
        }) { Text(stringResource(R.string.updates_dialog_see)) }
    },
    dismissButton = { TextButton(onLater) { Text(stringResource(R.string.updates_dialog_later)) } },
)

private val Extra.route: String
    get() = when (this) {
        Extra.BOOK_EXAMS -> Route.BOOKING
        Extra.EXAMS -> Route.EXAMS
        Extra.SUSPENSIONS -> Route.SUSPENSIONS
        Extra.MERITS -> Route.MERITS
        Extra.SECTION -> Route.SECTION
        Extra.FORMS -> Route.FORMS
        Extra.CHOICES -> Route.CHOICES
        Extra.AVAILABILITY -> Route.AVAILABILITY
    }

/** Due tocchi veloci aprono una volta sola. */
private fun NavHostController.open(route: String) = navigate(route) { launchSingleTop = true }

/** Senza [restore] la scheda si apre dall'inizio, non dalla pagina che vi era rimasta aperta. */
private fun NavHostController.toTab(route: String, restore: Boolean = true) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = restore
}

@Composable
private fun Tabs(current: String?, onTab: (String) -> Unit, onDonate: () -> Unit) {
    val density = LocalDensity.current
    // Tre voci e un pulsante in una riga: oltre questa misura le parole si spezzano. Il resto dell'app cresce senza limiti.
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
        Bar(current, onTab, onDonate)
    }
}

@Composable
private fun Bar(current: String?, onTab: (String) -> Unit, onDonate: () -> Unit) {
    Column {
        HorizontalDivider(color = Avis.colors.line)
        NavigationBar(containerColor = Avis.colors.bar, tonalElevation = 0.dp) {
            Tab.entries.forEach { tab ->
                NavigationBarItem(
                    selected = current == tab.route,
                    onClick = { onTab(tab.route) },
                    icon = { Icon(tab.icon, null) },
                    label = { Text(stringResource(tab.label), style = MaterialTheme.typography.labelSmall) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Avis.colors.accent,
                        selectedTextColor = Avis.colors.accent,
                        indicatorColor = Avis.colors.soft,
                        unselectedIconColor = Avis.colors.muted,
                        unselectedTextColor = Avis.colors.muted,
                    ),
                )
            }
            // Il gesto principale: rosso, sempre a portata di pollice, distinto dalle tre voci.
            Button(
                onDonate,
                Modifier.padding(start = 4.dp, end = 12.dp).align(Alignment.CenterVertically).heightIn(min = 56.dp),
                shape = RoundedCornerShape(28.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DonateRed, contentColor = Color.White),
                contentPadding = PaddingValues(start = 16.dp, end = 20.dp),
            ) {
                Drop(Color.White, Modifier.padding(end = 8.dp).width(17.dp))
                Text(stringResource(R.string.booking_open), style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
    }
}
