# L'app originale

Analisi statica di AVISNet Mobile (`it.caleidoscopio.avisnetmobile`, versione 1046): Cordova + jQuery Mobile, pagine HTML
in una WebView. Il codice e le risorse originali **non** fanno parte di questo repository.

## Problemi osservati e risposta in questa app

| Area | Nell'originale | Qui |
|---|---|---|
| Bordi curvi | Nessuna gestione delle safe area, intestazione a 41 px fissi: testi tagliati | Edge-to-edge con i margini di sistema |
| Navigazione | Ogni tocco ricarica la pagina e ripete l'avvio; tasto Indietro neutralizzato | Una sola `Activity`, navigazione Compose |
| Lentezza | Ritardi fissi (`setTimeout`) nei flussi, nessuna cache, ritardo casuale artificiale sullo stato delle province | Stato reattivo, cache in memoria, nessun ritardo |
| Errori | Oltre cento `alert()` bloccanti, messaggi tecnici, niente "Riprova", spinner che restano | Stati di caricamento, vuoto ed errore espliciti |
| Accessibilità | Aree di tocco piccole, colore come unico segnale, font fissi | Target da 48 dp, etichette, testo scalabile |
| Menu | Quattordici voci tutte uguali | Tessera, Agenda, Avvisi e "Dona" |
| Credenziali | Dati di accesso in `localStorage` non cifrato | Keystore, niente backup |
| Permessi | Molti permessi e SDK Firebase/pubblicità non necessari | Solo il necessario, nessuna analitica |
| Contenuti | HTML del server inserito nella pagina | Solo testo semplice |

## Flussi

- **Primo accesso:** scelta dell'AVIS (dal tracker) → handshake con le impostazioni della provincia → richiesta del PIN
  (nome, cognome, data di nascita, cellulare o e-mail) → accesso col PIN → Tessera.
- **Prenotazione:** tipo di donazione e sede (l'ordine dipende dalla provincia) → mese, settimana, giorno, orario →
  conferma. Se esiste già una prenotazione il server risponde con un codice che dice se si può cancellare.
- **Impostazioni per provincia:** un centinaio di flag nell'handshake decide cosa mostrare, cosa permettere e quali testi
  usare. L'app li rispetta.

Il dettaglio di chiamate, campi e formati è nel [Contratto API](api/00-overview.md).
