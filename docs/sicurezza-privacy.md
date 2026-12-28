# Sicurezza e privacy

L'app tratta dati sanitari. Queste regole valgono per ogni modifica.

## Dati personali

- PIN, `saltedPassword`, anagrafica, dati sanitari, id del donatore e testi delle risposte non finiscono **mai** in log,
  messaggi di eccezione, cause o `toString()`.
- Ogni tipo con dati personali sovrascrive `toString()` con un segnaposto (`"Appointment(***)"`).
- I parser lanciano errori con un motivo fisso, senza causa e senza corpo della risposta.
- I moduli di protocollo e dati non scrivono log (lo impongono i test).
- I testi del server si mostrano come testo semplice, mai come HTML.

## Sul telefono

- Credenziali cifrate con una chiave dell'Android Keystore, escluse dal backup. Il PIN non si salva.
- Blocco dell'app col blocco schermo del telefono: all'avvio e tornando dopo 30 secondi.
- Solo HTTPS (`network_security_config`).
- Anteprima nelle app recenti spenta.
- Sugli avvisi su disco restano solo impronte; a telefono bloccato la notifica non ha testo.

## Verso il server

- Solo il contratto che l'app ufficiale già usa, con l'account di chi usa l'app.
- Nessun tentativo di indovinare credenziali o identificativi, nessun sondaggio del server.
- Nessuna chiamata automatica a server veri: i test usano `HttpPort` finti e `https://example.test`.
- Le prove vere sono manuali, con il proprio account, prima in sola lettura.
- Chi trova un problema di sicurezza nel backend lo segnala in privato al fornitore, senza pubblicarlo.

## Verso GitHub

- L'app chiede a `api.github.com` qual è l'ultima release solo se si tocca "Controlla ora" o si accende "Controlla ogni
  giorno", **spento** all'inizio. Acceso, il controllo parte all'apertura dell'app, al massimo uno riuscito al giorno.
- GitHub vede l'indirizzo IP e il nome del client (`AVISNet-Next`). Nessun dato del donatore, della sua AVIS o del telefono.
- L'app non scarica e non installa aggiornamenti: apre la pagina della release nel browser.

## Nel repository

Mai dati veri (le fixture sono inventate), mai il codice o le risorse dell'app originale, mai APK, chiavi di firma o
file di credenziali.
