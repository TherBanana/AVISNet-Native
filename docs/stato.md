# Stato e cose aperte

Versione 0.11.0, al 22 dicembre 2026. "Provata" vuol dire con un account vero, su un telefono vero, in una sola provincia.

| Funzione | Stato |
|---|---|
| Accesso, richiesta del PIN, Tessera, profilo | provata |
| Prenotare, spostare, cancellare una donazione | provata |
| Scelte personali e disponibilità | provata |
| Sospensioni, benemerenze, sezione, blocco dell'app | provata |
| Elenco esami | provato solo vuoto |
| Referti PDF | non previsti: si leggono nell'app ufficiale (vedi [Scelte](scelte.md#referti)) |
| Avvisi come notifiche del telefono | da provare |
| Modulistica | mai provata col server vero |
| Prenotazione di esami | mai provata col server vero, né in lettura né in scrittura |
| Plasma, codice a barre con un lettore vero, TalkBack, rotazione | non confermati |

## Limiti noti

- Una prenotazione rifiutata per le credenziali porta al PIN anche se bastava ricalibrare l'orologio.
- Se il segno di "esito incerto" non si può scrivere, l'invio parte comunque; il segno non è legato all'account.
- Di due orari uguali si vede solo il primo.
- Una risposta a una scrittura senza `OperationOK` booleano conta come rifiuto, non come esito incerto.
- Se Android chiude l'app col selettore per salvare un modulo aperto, resta un file vuoto.
- La guardia sui sorgenti legge il manifest sorgente, non quello unito.

## Da verificare col server vero

- Se la sostituzione di un appuntamento è atomica, e cosa succede quando lo spostamento diventa una "richiesta".
- L'errore di un orario già preso, e il rifiuto di un doppione dopo un timeout.
- Le altre domande di [Domande aperte](api/99-open-questions.md).

## Prima di distribuire

1. Consenso di Caleidoscopio e AVIS (servizio, marchio, dati sanitari).
2. Controllare `appMinimumVersion` del tracker (vedi [Compilare](build.md#versione-dellapp-e-tracker)).
3. Creare e custodire una chiave di firma vera.
4. Decidere se accendere le scritture in `release`.
5. Con il consenso del fornitore: push vere.
