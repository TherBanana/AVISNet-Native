# Contribuire

Grazie. È un progetto personale: le risposte possono farsi attendere. Per modifiche grandi apri prima una issue.

## Etichette delle issue

Le mettono i moduli e l'automazione: `da valutare` all'apertura, `area: …` dalla scelta nel modulo, `dati personali` se
il testo sembra contenerne. A mano: togli `da valutare` dopo averla letta; metti `in attesa di risposta` quando serve
un'informazione (senza risposta la issue si chiude dopo quattro settimane).

Se tocchi l'automazione: `node --test .github/scripts/issues.test.js`.

## Preparare l'ambiente

Vedi [Compilare e provare](docs/build.md). Prima di aprire una pull request:

```
gradlew.bat test lint :app:assembleDebug     # ./gradlew su Linux e macOS
```

## Regole

Valgono quelle di [Sicurezza e privacy](docs/sicurezza-privacy.md). Le più importanti:

- **Nessun dato vero**: niente nomi, PIN, identificativi, risposte del server o schermate con dati di un donatore, né
  nel codice né nelle issue. I dati dei test sono inventati.
- **Nessuna chiamata a server veri** nei test o in automatico.
- **Niente dell'app originale**: codice, risorse, testi o APK.
- **Niente aggiramenti** delle restrizioni del fornitore (per esempio fingersi l'app ufficiale) e nessun sondaggio del
  server.
- Dati personali mai in log, eccezioni o `toString()`.

## Pull request

- Una cosa per volta, con i test.
- Messaggi di commit brevi, nel formato `tipo(modulo): cosa` (`feat(app): ...`, `fix(data): ...`, `docs: ...`).
- Interfaccia e documentazione sono in italiano; il codice segue lo stile del file che tocchi.

Inviando un contributo accetti che sia distribuito con la [licenza Apache 2.0](LICENSE).
