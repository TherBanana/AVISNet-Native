# AVISNet Mobile - Incertezze e piano di verifica

Elenco di cio' che la lettura statica del JS **non** permette di stabilire. Da verificare con chiamate reali (dall'utente, con le sue credenziali) o con il fornitore.
Priorita': **P0** blocca il login/le chiamate autenticate; **P1** cambia il modello dati/UX; **P2** rifinitura.
Prima di ogni verifica: nessun dato personale nei log, PIN e `saltedPassword` mai scritti su file.

## A. Bootstrap e autenticazione

| # | Prio | Domanda | Perche' conta | Come verificare |
|---|---|---|---|---|
| A1 | P0 | Forma esatta di `GetTimestamp` `d`: stringa nuda `"20261218101530123"`, stringa JSON annidata o oggetto? | Il parser Kotlin deve accettarla senza `eval` | Una `POST {}` e ispezione del body grezzo |
| A2 | P0 | Il timestamp e' l'ora a muro del server (fuso Europe/Rome)? Qual e' la tolleranza (secondi) prima di `LoginOR` in errore ("scaduta")? | Determina quando ricalcolare il delta | Chiamata autenticata con timestamp volutamente sfalsato di +30s/+5min/-5min (su un account di test dell'utente) |
| A3 | P0 | `saltedPassword` = `b64_sha512(PINinChiaro + IDSezione + "\|" + Numero)`? | Serve per la verifica locale del PIN (gate esami) e come cross-check | Dopo un login reale confrontare il valore restituito con la formula (solo localmente, senza stamparlo nei log) |
| A4 | P0 | `AvisNetMobileLogin`/`ShortLogin` con `ParamSalted:false`: cosa contiene `Warning` quando `ReturnSalted:false`? Gli indici cambiano? | Il client usa sempre `ReturnSalted:true` | Un login reale; non serve il ramo `false` |
| A5 | P0 | Messaggi/`Error` esatti del `LoginOR` per: PIN errato, PIN scaduto, utente non trovato, timestamp scaduto, account bloccato | Mappatura errori -> UX (non esistono codici strutturati) | Provare PIN errato (1 volta: rischio blocco) e annotare testi; chiedere al fornitore la lista |
| A6 | P1 | Validita' e vita utile del PIN (SMS/e-mail): monouso, a tempo, rigenerato a ogni `CreaUtente`? Lunghezza? | Flusso "PIN dimenticato" e testi | Provare `CreaUtente` + login |
| A7 | P1 | `CreaUtente` per utente esistente con dati non corrispondenti: errore o invio comunque? Rate limit? | Anti-abuso e testi | Prove controllate con account dell'utente |
| A8 | P1 | Il `saltedPassword` scade/si invalida (es. al nuovo `CreaUtente`)? | Gestione "sessione scaduta" | Dopo un nuovo `CreaUtente`, riusare il vecchio `saltedPassword` |
| A9 | P1 | Il server accetta `IDSezioneDonatore`/`NumeroDonatore` sia string sia int nel dialetto C? E nei CRUD `DonatoreKey`/`IDSezione...` sia int sia string? | Il legacy mescola i tipi | Verificare con un client tipizzato che serializza int; fallback a string |
| A10 | P1 | `SetDeviceID`: risposta completa, effetto di `UUID`, `IgnoreBatteryOptimization` (tipo), come disattivare al logout? | Evitare push duplicate/dopo logout | Chiamata reale + chiedere al fornitore un metodo di de-registrazione |
| A11 | P2 | Il tracker: elenco reale dei campi, formato di `provinceAlertDate`, tipo di `appMinimumVersion` (int o stringa), mappatura con `versionCode`/`versionName` | Controllo versione/aggiornamento | `GET` del tracker (solo quando l'utente autorizza), ispezione offline |
| A12 | P1 | I server provinciali sono tutti HTTPS? Certificati validi? | Android 9+ blocca il cleartext; senza HTTPS la `network_security_config` serve | Ispezionare `provinceWebServiceRoot` nel tracker |
| A13 | P2 | Eventuale rate limit/WAF sugli header (User-Agent, Origin: l'app legacy invia l'origin `file://`/`http://localhost`) | Possibili 403 con un client nativo | Prima chiamata reale con client nativo, annotare l'esito |

## B. Handshake e configurazione

| # | Prio | Domanda | Note |
|---|---|---|---|
| B1 | P1 | `GenericPayload`: chiavi extra non lette dal legacy? Tipo dei flag (stringa `"1"` vs numero vs booleano)? | Il parser Kotlin deve accettare tutti e tre per ogni flag |
| B2 | P1 | `provinceAllowsSMS/EMail` assenti: significano "consentito"? | Il legacy mostra i campi se `!= 0` |
| B3 | P2 | `HandshakeLocalized` accetta altre lingue oltre `it-IT`, `de-DE`? (`it-LA` ladino in stand-by) | Selettore lingua |
| B4 | P1 | `provinceStatus != 1`: il server risponde comunque 200 con payload parziale? | Il client nuovo deve bloccare |

## C. Entita' CRUD (dialetto D)

| # | Prio | Domanda | Note |
|---|---|---|---|
| C1 | P1 | Semantica di `MaxRows`, `StartPage`, `StartRow` (il legacy usa sempre `StartPage:0`, `StartRow:null` e aumenta `MaxRows` di 10): paginazione server reale? `MaxRows:0` = tutti? | Usare lo stesso schema "MaxRows crescente" finche' non verificato; poi eventualmente `StartPage` |
| C2 | P1 | `Prossimi` in `DonatoreAppuntamento`: tipo (int, bool, enum?) e semantica di `-1` | Il legacy invia `1` / `-1` |
| C3 | P1 | `OrderByExpression`: e' interpretata lato server o e' una whitelist? Valori diversi da quelli usati sono accettati? | Non modificare i valori; usare solo quelli osservati |
| C4 | P1 | `Result` per campi `null`: `null`, `""`, `"Nessun valore"`? Quali campi? | Applicare `isValued` ovunque |
| C5 | P1 | `DonatoreWS.GetEntities` restituisce sempre 1 elemento? Cosa succede con `ConsideraDonazioniAnnullate`? | Tesserino |
| C6 | P1 | Campo `Sezione` dell'entita' donatore: sempre presente? Il fallback `SezioneWS.ReadByKey` quando? | Evitare una chiamata in piu' |
| C7 | P1 | `DonazioneWS` con `IDSezione:null, Numero:null, SoloUltimo:1` (il legacy invia `NaN` -> `null`): confermare che e' ok | Ultima donazione |
| C8 | P2 | Entita' `DonatoreVocePrivacy`: nome/URL reali (il legacy usa una variabile non definita) | Funzione non operativa nel legacy |
| C9 | P2 | Operazione `Create` (presente in `caleidorm`): usata da qualche flusso? | Non risulta usata dalle pagine analizzate |
| C10 | P1 | Formato di `DataOraXCG` delle donazioni (`yyyyMMddHHmmss`? solo `yyyyMMdd`?) | Il legacy mostra data e ora |
| C11 | P2 | Presenza di `/Date(...)/` in qualche campo non osservato | Nessuno osservato |

## D. Prenotazioni

| # | Prio | Domanda | Note |
|---|---|---|---|
| D1 | P0 | Formato delle chiavi di `Mesi` (id usato come `Month`) | Probabile `yyyyMM`; il client lo tratta come stringa opaca: farlo anche in Kotlin |
| D2 | P0 | `GetGiorniPerDonazione`: `StartDate`/`EndDate` come numero (come fa il legacy) o stringa? | Il legacy li invia come numeri; il server li accetta evidentemente. Provare prima la stringa; in caso di errore usare il numero |
| D3 | P0 | Struttura di `FasceOrarie`: chiave e valore hanno entrambi i 6 campi? Chi e' mostrato, chi inviato? | Il legacy mostra `valore.split("\|")[4]` e invia i campi del valore |
| D4 | P1 | Tipo di `MessaggioPrenotazione` in `PrenotaOrario` (bool/stringa?) | Il legacy lo valuta come truthy |
| D5 | P1 | `ESISTECONVOCAZIONE`: cancellabile o no? (il legacy cade nel default per mancanza di `break`) | Si consiglia "non cancellabile" |
| D6 | P1 | Codici "prenotazione esistente" non elencati (il default li tratta come cancellabili) | Il server rifiutera' se non consentito |
| D7 | P1 | Formato di `IDSezione/Numero` per le proposte: il prefisso `P_` e' solo client? | Vedi `Appuntamenti` tipo `4` |
| D8 | P1 | Fusi/ora legale delle fasce orarie e di `GiornoDonazione` | Ora locale del server |
| D9 | P2 | Concorrenza: cosa succede se la fascia e' stata presa nel frattempo (messaggio d'errore)? | UX di errore |
| D10 | P2 | `Settimane`: formato del valore `"yyyyMMdd-yyyyMMdd"` | Inferito da `split("-")` |

## E. Esami e file

| # | Prio | Domanda | Note |
|---|---|---|---|
| E1 | P1 | `RefertiEsame`: oggetto o array? Campi `NomeFile`/`NomeFileFirmato` | Il legacy tratta entrambe le forme |
| E4 | P2 | `HEAD` su `.aspx` per i nomi file (`openFile`): necessario? | Nel client nativo usare `Content-Disposition` del `GET` |
| E5 | P2 | Limite dimensione `SendDonatoreAvatar` (ASMX `maxJsonLength` default 2 MB) | Il legacy ridimensiona a 1024 px, q50 |

## G. Piano di verifica minimo (una sessione con le credenziali dell'utente)

Ordine suggerito, ogni passo e' in sola lettura salvo dove indicato; nessun dato personale va salvato nei test/fixture del repository (usare solo fixture sintetiche derivate dalla struttura osservata):

1. `GET` tracker (A11, A12) e scelta provincia; salvare **solo** la struttura (chiavi/tipi) come fixture anonimizzata.
2. `Handshake` (B1, B2, B4), `GetTimestamp` (A1, A2).
3. Login con il PIN dell'utente (A3-A6; una sola prova di PIN errato, solo con consenso esplicito dell'utente per il rischio di blocco).
4. `DonatoreWS.GetEntities` (C4, C5, C6) e `DonazioneWS` (C7, C10), `DonatoreAppuntamentoWS` (C1, C2).
5. Prenotazioni: **solo** i metodi di lettura (`GetElencoTipiPrelievo` ... `GetFasceOrariePerDonazione`: D1, D2, D3). **Non** chiamare `PrenotaOrario`/`CancellaPrenotazione` su dati reali senza consenso esplicito (modificano lo stato presso l'AVIS).
6. `GetElencoEsamiPerDonatore`/`GetElencoRefertiPerEsami` (E1).
7. `SetDeviceID` (A10): scrive lato server (registra il dispositivo): eseguirlo solo con l'app definitiva e con il consenso dell'utente.

## H. Divergenze/bug del legacy da NON replicare

| Dove | Problema | Scelta per il client nuovo |
|---|---|---|
| `caleidoglb.js:211` | controllo licenza su `provinces[0]` | usare la provincia scelta |
| `caleidoajax-1.0.0.js:63-66` | `provinceStatus != 1` non blocca il flusso | bloccare con messaggio |
| `Appuntamenti.js:130` | `Prossimi` `-1` trattato come truthy nell'etichetta | etichetta dal valore effettivo |
| `Prenotazioni.js:193-197` | mancato `break` per `ESISTECONVOCAZIONE` | non cancellabile |
| `Prenotazioni.js:205` | condizione invertita sul limite giorni | usare il campo [5] o, se manca, il payload |
| `Donatore.js:464,475` | punto prelievo/gruppo mostrano il campo "generico" invece di `...Preferito` | verificare quale campo e' valorizzato |
| `Donatore.js:769` | `donatoreVocePrivacy` non definita | ignorare `VociCustom` |
| `Esami.js` | `IdSezione` vs `IDSezione` | accettare entrambi |
| `caleidoajax-1.0.0.js:36` | `eval()` su risposte | JSON parser |
| `caleidolib.js:239-244` | `toProperCase` no-op | rispettare `CasingSezione`, il casing dei nomi persona e' quello del server |
| `Registrazione.js:1228-1236` | solo le licenze 2/3 bloccano; testi localizzati | mantenere |
| Generale | PIN, `saltedPassword`, timestamp in `localStorage` non cifrato | Keystore + escludere dal backup |

## I. Domande emerse nella parte 3 (API tipizzate v1)

Nate scrivendo e rivedendo `core/protocol` (parte 3). Si chiudono con la stessa sessione di verifica della sezione G, **solo in lettura**; la colonna "Passo G" dice in quale passo. Finche' non sono chiuse il codice e' difensivo come indicato.

| # | Prio | Domanda | Comportamento attuale del client | Passo G |
|---|---|---|---|---|
| I1 | P1 | `TipiPrelievo`/`SediPrelievo`/`Mesi`/`Settimane`/`Giorni`/`FasceOrarie` sono oggetti JSON o array di coppie `{Key,Value}`? | Solo oggetti; un array e' `Malformed` (messaggio fisso). Mappa vuota, `null`, assente o stringa non valorizzata = lista vuota | 5 |
| I2 | P1 | Tipo JSON degli id di sede e di tipo donazione (numero o stringa) | Preservato e rimandato tal quale (`BookingId`); nessuna conversione | 5 |
| I3 | P1 | Per l'aferesi il campo `[5]` di `ESISTE...` e' davvero `giorniLimite`? (per gli esami e' `idReparto`) | Letto come giorni di preavviso; un valore negativo vale "non indicato" e si usa `GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi`, poi 0 | 5 |
| I4 | P2 | `Tipo` di appuntamento oltre 8 e presenza costante di `Passato` | `Tipo` sconosciuto = `NONE`; `Passato` mancante = `false` | 4 |
| I5 | P1 | `Result` di una lista vuota: `[]`, `null`, `""` o il segnaposto "Nessun valore"? | Tutti letti come lista vuota (e conteggio 0, sezione non trovata); `{}` o un array dove serve un oggetto restano `Malformed` | 4 |
| I6 | P1 | `CancellaPrenotazione`: `Error` con `|` (formato macchina con data e chiavi) | `Application(null)` senza il testo del server (porta dati personali) | 5 (solo con consenso) |
| I7 | P2 | Errore di `GetLanguageDonatore`/`SetLanguageDonatore` su server non aggiornati: HTTP 500 o `Application`? | Propagato; il chiamante ricade sul locale del dispositivo | 4 |
| I8 | P1 | Lunghezza di `DataXCG` (appuntamenti), `DataOraXCG` (donazioni) e `DataOraInvioXCG` (notifiche): solo 8 cifre o anche 12/14/17? Il legacy (moment non stretto) legge le prime 8 cifre di qualunque lunghezza | `DataXCG` solo 8 cifre, gli altri due 8 o 14 cifre; altre lunghezze = data `null`. Se la verifica le smentisce la correzione e' una riga (leggere le prime 8 cifre). Vedi anche C10 | 4 |
| I9 | P1 | Valore di `Giorni` e `Settimane` come numero JSON (data `yyyyMMdd` senza virgolette)? | Solo stringhe; un numero scarta la voce e, se non resta nulla, `Malformed` "agenda illeggibile" (il wizard si ferma). Vedi D2, D10 | 5 |
| I10 | P2 | Come scrive il server il segnaposto "Nessun valore" in un testo libero (es. `Messaggio` di una notifica che contiene "nessun valore fuori norma")? | `isValued` esclude qualunque stringa che *contiene* il segnaposto (parita' col legacy): un testo lungo che lo contiene diventa "senza valore". Da rivalutare (confronto esatto) dopo C4 | 4 |
| I11 | P2 | Mappe del wizard con etichetta vuota (dopo `trim`) o id `""`/segnaposto: capitano? | Non scartate in silenzio (il contratto non lo prevede) | 5 |
| I12 | P1 | `MessaggioPrenotazione` di `PrenotaOrario`: il numero `2` e la stringa `"2"` | Numero diverso da 0/1 = proposta; stringa valorizzata non booleana = confermata con quel testo (asimmetria nota, vedi D4) | solo con consenso |

## J. Risultati della verifica manuale del 2026-12-19 (programma a riga di comando, solo lettura)

Una provincia, un account di prova, `--step 1` e `--step 2`. Il programma stampa solo struttura: dove sotto si dice "numero" o "stringa" e' il tipo JSON, il valore non e' mai stato visto. Un solo account e una sola provincia: cio' che e' "confermato" lo e' per questo server.

### Chiuse o confermate

| # | Esito |
|---|---|
| A1 | `d` di `GetTimestamp` e' una **stringa di 19 caratteri** = i 17 cifre tra virgolette letterali (`"\"yyyyMMddHHmmssSSS\""`). E' la variante gia' prevista da `AvisClient.unquote`; calibrazione riuscita, scarto dall'ora del PC 0 minuti |
| A3 (in parte) | Il login restituisce `Warning` di 122 caratteri e 6 parti `\|`, il parser ricava credenziali e profilo. Le chiamate firmate successive passano `BaseOR`/`LoginOR`: la firma con il `saltedPassword` restituito funziona. La formula del sale non e' stata confrontata (il programma non la verifica) |
| A12 | Tutti i 34 `provinceWebServiceRoot` del tracker sono HTTPS |
| A13 | Nessun 403/WAF con un client nativo (`java.net.http`, senza `Origin`) |
| B1 | Tutti i valori di `GenericPayload` (98 flag) sono **stringhe** (anche vuote, fino a 10160 caratteri) |
| C10 / I8 | `DataOraXCG` delle donazioni: **14 cifre** (`yyyyMMddHHmmss`). `DataXCG` degli appuntamenti: **8 cifre**; `OraXCG` e' una stringa di 0-5 caratteri (a volte vuota). `DataOraInvioXCG` delle notifiche: **non verificata** (nessuna notifica) |
| I1 | I sei elenchi del wizard sono **oggetti JSON** `etichetta -> id`, mai array |
| I2 | Id del tipo di prelievo: **stringa** di 1 carattere; id della sede: **numero**; id del mese: **numero**. Il client li rimanda tal quali (`BookingId`) |
| I9 / D10 | `Giorni` e `Settimane` hanno valori **stringa**: `Giorni` 8 cifre (`yyyyMMdd`), `Settimane` `yyyyMMdd-yyyyMMdd` (17 caratteri) |
| D1 | Le chiavi di `Mesi` sono **etichette** (10-13 caratteri, mese e anno), il valore e' un **numero**: l'id e' il valore, non la chiave. Il formato del numero (`yyyyMM`?) non si e' visto; il client lo tratta come opaco |
| D2 | `StartDate`/`EndDate` di `GetGiorniPerDonazione` inviati come **numeri**: il server li accetta. La forma stringa (`--days-as-strings`) non e' stata provata, non serve |
| D3 | `FasceOrarie`: chiave **e** valore hanno la forma a 6 parti `n\|nn\|nnn\|-n\|hh:mm\|n`; la parte `[4]` e' l'ora, come nel legacy. Il client legge solo il valore (la chiave e' ignorata): coerente |
| I5 | Una lista vuota (appuntamenti futuri, notifiche) e' `Result: []`, non `null` ne' stringa |
| I4 (in parte) | Sugli appuntamenti passati nessun `Tipo` sconosciuto (`typeNone=0`), `Passato` sempre presente |
| A9 (in parte) | Nel dialetto D (CRUD) le chiavi del donatore funzionano come le serializziamo. Nel dialetto C il wizard funziona con le chiavi **stringa** di default. Le chiavi **intere** (usate da `LanguageApi`) non sono confermate: vedi I7 |

### Aperte, o nuove

| # | Esito |
|---|---|
| I7 / A9 | `LanguageWS.GetLanguageDonatore` risponde **HTTP 200** (il metodo esiste), `BaseOR`/`LoginOR` ok, ma `MethodOR.OperationOK=false` con un `Error` di 37 caratteri: il client lo propaga come `Application` (non HTTP 500). **Non si sa perche'**: puo' essere "lingua non impostata", "selezione lingua non abilitata per la provincia" (il flag `AllowUserLanguageSelection` c'e', il valore non si e' visto) oppure il rifiuto delle chiavi intere. Il contratto dice che non e' bloccante: `:data` deve ricadere sul locale del dispositivo. Per capire serve il testo dell'errore o una prova con le chiavi stringa |
| J1 | **Nuova.** In **tutte** le risposte riuscite del wizard (`CalendarioDonatoreWS`) `MethodOR.Error` e' una **stringa non nulla di 19 caratteri** con `OperationOK=true`. Il client la ignora quando `OperationOK=true` (corretto), ma un chiamante non deve mai leggere `Error` come segnale di fallimento |
| J2 | **Nuova.** Il tracker ha campi non letti dal client: due chiavi opzionali (di 18 e 26 caratteri, la seconda con un testo di ~153 caratteri) e almeno un elemento di `provinces` che il programma ha stampato come mappa di 16 chiavi. Il parsing e' riuscito (34 province), nessun effetto; i nomi non sono stati visti |
| A4, A5, A6, A8, A10 | Non toccate: servono prove con effetti (PIN errato, `SetDeviceID`) o piu' login |
| I3, I6, I12, D4 | Non toccate: `GetPrenotazioneInfo` e' stato **saltato** perche' non c'erano appuntamenti futuri. Si possono provare solo con una prenotazione esistente, fatta dall'utente con l'app ufficiale |
| B2, B4, B3 | Non toccate (la provincia e' abilitata, `provinceEnabled=true`) |
| I8 (notifiche), C4, I10 | Non verificabili senza notifiche recenti |
