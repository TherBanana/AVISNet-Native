# Metodo di lavoro

## Dall'APK al contratto

Il contratto in `api/` è ricostruito leggendo il JavaScript contenuto nell'APK, senza chiamare i server. Ogni
affermazione è marcata: `[O]` osservata nel codice, `[I]` inferita, `[?]` da verificare. I riferimenti
`file:riga` puntano ai file di `assets/www` dell'APK, non inclusi qui.

Le domande aperte si sono poi chiuse con un piccolo programma a riga di comando, usato una volta col proprio account: solo
letture, PIN digitato senza eco e mai salvato, a schermo solo la **struttura** delle risposte (nomi dei campi e tipi),
mai i valori. Gli esiti sono nella [sezione J](api/99-open-questions.md). Il programma, esaurito il suo compito, è stato
rimosso.

## Sviluppo

- TDD: test rosso, implementazione, verde. Fixture sempre inventate.
- Review indipendente di ogni blocco, soprattutto dove si scrive sul server. Non tutte le ultime correzioni hanno avuto
  una seconda review.
- Verifica finale sul telefono dell'autore.
