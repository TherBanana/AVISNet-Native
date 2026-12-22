# Scelte e motivi

## Tecnologia

| Scelta | Motivo |
|---|---|
| Nativo Kotlin + Compose + Material 3 | Risolve alla radice bordi curvi, lentezza e aspetto datato. Scartati: rifare l'HTML in Cordova (resta una WebView), Flutter e React Native (serve solo Android) |
| Protocollo e dati in moduli JVM puri | Si testano in fretta e senza Android SDK |
| OkHttp, `kotlinx.serialization` sul solo albero JSON | Le risposte sono irregolari: parser espliciti, con messaggi di errore che non contengono il corpo |
| Nessuna libreria di DI, un solo `ViewModel` | L'app è piccola |
| `MODERN_TLS` senza pinning | Un server per provincia, certificati di terzi |
| Cache solo in memoria (1 ora per tracker e provincia) | Niente dati sanitari su disco |
| `User-Agent: AVISNet-Next` | Il client si dichiara per quello che è, non finge di essere l'app ufficiale |

## Prodotto

- **Solo italiano.** AVIS opera in Italia. `LanguageApi` resta nel protocollo ma non è usata. L'app originale ha anche il
  tedesco.
- **Una goccia rossa è una donazione.** Il rosso è riservato al sangue e al gesto di donare, mai agli errori.
- **Niente logo AVIS** e nessuna icona o font dell'app originale: il codice a barre Code 39 è disegnato, non è un font.
- **Ogni invio passa da un riepilogo** con conferma esplicita. L'app ufficiale invia le scelte personali a ogni tocco.
- **Se il dato non è noto, non si inventa.** Per le disponibilità l'ufficiale manda "0" come contatto; qui va scelto.

## Avvisi senza push

Le notifiche push richiederebbero il progetto Firebase dell'app ufficiale: un token vale solo per il progetto che l'ha
emesso. Le chiavi estratte dall'app ufficiale **non** si usano e la registrazione del dispositivo resta spenta. Al loro
posto un `JobScheduler` rilegge gli avvisi circa ogni 6 ore e notifica quelli nuovi. È spento finché l'utente non lo
accende; dalle 22 alle 8 è silenzioso.

## Prenotazioni

- Lo stato si rilegge quando si tocca "Sposta" o "Cancella"; se l'appuntamento è cambiato non si tocca.
- Spostando, il vecchio appuntamento lo chiude il server nella stessa richiesta.
- Un invio dall'esito incerto lascia un segno (un file vuoto, senza dati personali) che resta anche dopo un riavvio e
  chiede di controllare gli appuntamenti.
- Le scelte personali, a differenza delle prenotazioni, impostano un valore intero: ripeterle non fa danni, e l'esito si
  verifica rileggendo il profilo.

## Referti

L'app elenca gli esami ma **non scarica i referti**: il server ne consente la visualizzazione solo da AVISNet Mobile.
È una restrizione del fornitore e **non va aggirata**; per leggere un referto si usa l'app ufficiale.
