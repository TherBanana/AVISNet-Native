# AVISNet Native

Client Android nativo (Kotlin, Jetpack Compose, Material 3) per i donatori AVIS, scritto da zero al posto dell'app ufficiale
AVISNet Mobile, che è un'app Cordova + jQuery Mobile in WebView. In app si chiama **Goccia**.

!!! warning "Progetto personale, non ufficiale"
    Non è affiliato, approvato o sostenuto da AVIS né da Caleidoscopio. Nomi e marchi sono dei rispettivi titolari.
    L'app parla con il backend esistente usando le credenziali del donatore, che vede solo i propri dati. Il protocollo è
    ricostruito dall'app ufficiale e può cambiare senza preavviso. Prima di distribuire l'app (store o APK) serve il
    consenso di Caleidoscopio e AVIS: tratta dati sanitari su un servizio di terzi.

## Cosa fa

- Accesso con PIN (scelta dell'AVIS, richiesta del PIN), sessione cifrata, blocco dell'app col blocco schermo del telefono.
- Tessera con codice a barre, storico delle donazioni, agenda, avvisi, profilo.
- Prenotazione, spostamento e cancellazione di donazioni ed esami (invio [spento per default](build.md)).
- Esami, sospensioni, benemerenze, sezione, modulistica.
- Scelte personali e disponibilità.

Quanto è stato provato davvero, funzione per funzione, è in [Stato e cose aperte](stato.md).

## Schermate

Generate dai test, con dati inventati.

| Tessera | Agenda | Prenotazione |
|---|---|---|
| ![Tessera](assets/screenshots/card-light.png) | ![Agenda](assets/screenshots/agenda-chiaro.png) | ![Riepilogo](assets/screenshots/booking-riepilogo.png) |
