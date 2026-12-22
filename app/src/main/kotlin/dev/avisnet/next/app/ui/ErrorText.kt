package dev.avisnet.next.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.avisnet.next.app.R
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataError.ProvinceDisabled.Reason

/** Titolo e testo di un errore. Contiene testo del server: si mostra, non si registra mai. */
class ErrorText(val title: String, val body: String) {
    override fun toString(): String = "ErrorText(***)"
}

/**
 * Il testo di un errore di LETTURA. Gli errori di un accesso hanno testi propri (vedi `AuthRepository`): un guasto di rete
 * durante un login non e' "nessuna connessione". Il testo del server e' semplice testo, mai HTML.
 */
@Composable
fun DataError.text(): ErrorText = when (this) {
    DataError.Offline, DataError.Timeout -> of(R.string.error_offline_title, R.string.error_offline_body)
    is DataError.ServerUnavailable -> of(R.string.error_server_title, R.string.error_server_body)
    DataError.SecureConnectionFailed -> of(R.string.error_secure_title, R.string.error_secure_body)
    DataError.ProtocolChanged -> of(R.string.error_protocol_title, R.string.error_protocol_body)
    is DataError.ServiceOutage -> of(R.string.error_outage_title, R.string.error_outage_body, message)
    is DataError.AppBlocked -> of(R.string.error_blocked_title, R.string.error_blocked_body, message)
    is DataError.UpdateRequired -> of(R.string.error_update_title, R.string.error_update_body)
    is DataError.ProvinceDisabled -> of(
        R.string.error_province_title,
        when (reason) {
            Reason.NOT_ENROLLED_MOBILE -> R.string.error_province_mobile
            Reason.NOT_ENROLLED_SOFTWARE -> R.string.error_province_software
            Reason.SERVICE_DISABLED -> R.string.error_province_disabled
        },
    )
    is DataError.ServerMessage -> of(R.string.error_generic_title, R.string.error_generic_body, text)
    is DataError.SessionExpired -> of(R.string.error_generic_title, R.string.error_generic_body, serverMessage)
    is DataError.LoginRejected -> of(R.string.error_generic_title, R.string.error_generic_body, serverMessage)
    DataError.NotLoggedIn, DataError.WritesDisabled, DataError.AlreadyInProgress, is DataError.Unknown ->
        of(R.string.error_generic_title, R.string.error_generic_body)
}

@Composable
private fun of(@StringRes title: Int, @StringRes body: Int, fromServer: String? = null) =
    ErrorText(stringResource(title), fromServer ?: stringResource(body))
