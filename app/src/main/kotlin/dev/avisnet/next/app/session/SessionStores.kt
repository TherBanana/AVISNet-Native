package dev.avisnet.next.app.session

import android.content.Context
import dev.avisnet.next.data.SessionStore
import java.io.File

/** La sessione del donatore: cifrata con una chiave del Keystore, fuori da backup e trasferimenti. */
fun sessionStore(context: Context): SessionStore =
    EncryptedSessionStore(File(context.noBackupFilesDir, "session"), KeystoreKeys(context.applicationContext))
