# Compilare e provare

## Requisiti

- JDK 17 o superiore (21 per i test di `:app`, richiesto da Robolectric). Gradle lo scarica il wrapper (versione e SHA-256 fissati).
- Android SDK solo per `:app` (piattaforma `android-37.0`), con il percorso in `local.properties` (`sdk.dir=...`).
  `:core:protocol` e `:data` sono Kotlin/JVM puro e i loro test girano senza SDK.

## Comandi

Su Windows `gradlew.bat`, su Linux e macOS `./gradlew`.

```
gradlew.bat test                      # tutti i test
gradlew.bat :core:protocol:test       # protocollo
gradlew.bat :data:test                # livello dati
gradlew.bat :app:testDebugUnitTest    # app (Robolectric); schermate in app/build/screenshots
gradlew.bat :app:assembleDebug        # APK di prova
```

Nessun test chiama un server vero.

## Invio di modifiche al server

Prenotare, spostare, cancellare e cambiare le scelte personali modificano dati presso l'AVIS. Nella build `release`,
quella distribuita, l'invio è **acceso**. In `debug` e `prova` è **spento** se non lo si accende alla compilazione:

| Proprietà Gradle | Cosa accende |
|---|---|
| `-Pavis.bookingWrites=true` | prenotazioni (donazioni ed esami) |
| `-Pavis.choiceWrites=true` | scelte personali e disponibilità |

Non scrivere queste proprietà in un
`gradle.properties` o in una variabile d'ambiente: resterebbero accese senza accorgersene.

## Varianti

- `debug`: sviluppo.
- `prova`: come `release` (R8, risorse ridotte, non debuggabile) ma firmata con la chiave di debug, così si installa sopra
  una build precedente senza perdere i dati. Non va distribuita.
- `release`: firmata solo se `AVIS_KEYSTORE_FILE` e `AVIS_KEYSTORE_PASSWORD` sono impostate (alias `avisnet`).

```
gradlew.bat :app:assembleProva "-Pavis.bookingWrites=true" "-Pavis.choiceWrites=true"
```

## Versione dell'app e tracker

Sono due numeri distinti, entrambi in `app/build.gradle.kts`:

- `versionCode` serve solo ad Android e cresce di uno a ogni release.
- `PROTOCOL_VERSION` (1046) è la versione dell'app ufficiale da cui è ricostruito il protocollo. Il tracker dichiara una
  versione minima (`appMinimumVersion`, 4 cifre) nella stessa scala: se la supera, tutti gli utenti vedono "Serve una
  versione più recente". Va controllato prima di ogni distribuzione (domanda A11 in
  [Domande aperte](api/99-open-questions.md)) e si alza **solo** dopo aver verificato che il protocollo sia ancora quello.

## Pubblicare una versione

1. Aggiornare `versionName` e **aumentare** `versionCode` in `app/build.gradle.kts` (Android rifiuta un aggiornamento con
   un codice più basso). `PROTOCOL_VERSION` di norma non si tocca: vedi sopra.
2. Aggiungere in `CHANGELOG.md` la sezione `## <versionName>`: diventa il testo della release.
3. Dopo il commit su `main`, creare il tag e inviarlo: `git tag v0.12.0` e `git push github v0.12.0`.

Il tag deve essere `vX.Y.Z` e la release non una bozza né una prerelease: è quella che l'app confronta con la propria
versione in "Informazioni sull'app", mostrando il testo di `CHANGELOG.md`.

Il workflow `Release` prova il codice, compila e firma l'APK, ne attesta la provenienza e crea la release con
`SHA256SUMS`. Avviato a mano (`workflow_dispatch`) fa tutto tranne la release. La chiave di firma è nei segreti
dell'ambiente GitHub `release`: **va conservata anche fuori da GitHub**, perché senza non si possono aggiornare le
installazioni esistenti.

## Questa documentazione

È un sito [Zensical](https://zensical.org), configurato in `zensical.toml`.

```
uvx zensical serve    # anteprima su http://localhost:8000
uvx zensical build    # sito statico in site/
```
