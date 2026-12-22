# AVISNet Mobile - Endpoint del perimetro v1

Legenda `[O]` osservato / `[I]` inferito / `[?]` da verificare: vedi `00-overview.md`. Percorsi relativi a `reference/legacy-www/`.
URL = `<serverRoot>WebServices/<WS>.asmx/<Metodo>` con `serverRoot = provinceWebServiceRoot + "Server/"` (tutti `POST`, tranne dove indicato).
Dialetti A/B/C/D: vedi `00-overview.md` sez. 3. Per brevita': "creds auto" = dialetto C/D con credenziali aggiunte dal client (sez. 4 dell'overview).

Indice:

1. Tracker e province
2. Bootstrap: GetTimestamp, Handshake, GenericPayload
3. Login e PIN (CreaUtente, AvisNetMobileLogin, AvisNetMobileShortLogin) + sequenze
4. Donatore / Tesserino / dati utente
5. Appuntamenti
6. Prenotazioni (prenota prelievo)
7. Donazioni
8. Notifiche e registrazione dispositivo
9. Lingua

---

## 1. Tracker e selezione provincia

### 1.1 `GET <trackerLocation>?ts=<cache-buster>`

- Fonte: `Common/caleidourl.js:17-19`, `Common/caleidoglb.js:132-306`. Struttura completa del JSON in `00-overview.md` sez. 1.1.
- Nessun parametro utile oltre al cache-buster; nessuna autenticazione `[O]`.
- Logica da riprodurre:
  1. `trackerStatus != 1` -> mostra `trackerMessage` e ritenta ogni 5 s.
  2. `avisNetMobile.appStatus != 1` -> mostra `appMessage` e ritenta.
  3. Mostra `provinces[]` (nome: cascata `provinceName_<locale>` -> traduzione -> `provinceName` -> `provinceId`). Escludere/bloccare con messaggio le province con `provinceLicenseStatus` 2 o 3.
  4. Alla selezione: mostrare l'eventuale avviso (`provinceAlertMessage[_<locale>]`, condizionato da `provinceAlertDate`; bloccante se `provinceAlertBlocking == 1`; link store `provinceAlertURL[_Android]`).
  5. Salvare `serverURL = provinceWebServiceRoot` e fare l'handshake **non localizzato** (sez. 2.2).
- Incertezze `[?]`: formato di `provinceAlertDate`; se esistono altri campi non letti dal legacy (da ispezionare il JSON reale); tipi esatti (`provinceLicenseStatus` e' confrontato con `switch`/`===`: intero `[I]`, `appStatus`/`trackerStatus` con `!=`: intero o stringa).

---

## 2. Bootstrap per provincia

### 2.1 `LoginWS.asmx/GetTimestamp` (dialetto A)

- Fonte: `Core/caleidoajax-1.0.0.js:20-58`; URL costruito in `Common/caleidoglb.js:31-33` (`webServicePath + "/GetTimestamp"`).
- Request: body `{}`.
- Response `[O]`: `{"d": <ts17>}`; `d` viene passato a `eval` se stringa e poi a `moment(data, "YYYYMMDDHHmmssSSS")`.
  Esempio atteso `[I]`: `{"d":"20261218101530123"}`.
- Errori: solo HTTP/rete (alert `ErroreGenericoTimestamp` o `msg.message`).
- Uso: calcolo del delta (overview 4.5). Va chiamato prima di qualunque chiamata autenticata e di `AvisNetMobileLogin` salted.
- `[?]`: forma esatta di `d` (stringa nuda vs stringa JSON vs oggetto); se il fuso del server e' Europe/Rome.

### 2.2 `HandshakeWS.asmx/Handshake` e `HandshakeWS.asmx/HandshakeLocalized` (dialetto A)

- Fonte: `Core/caleidoajax-1.0.0.js:492-543` (chiamata), `:60-490` (`SetUserDataFromPayload`, parsing del payload).
- Request:
  - `Handshake`: `{}`
  - `HandshakeLocalized`: `{"Language": "it-IT"}`. Usare `HandshakeLocalized` solo se il payload precedente aveva `AllowUserLanguageSelection == "1"` (altrimenti il metodo puo' non esistere su server non aggiornati) `[O]` (`caleidoajax-1.0.0.js:496-498`, `Registrazione.js:1213-1217`).
- Response `[O]`: `d` (stringa JSON da riparsare **oppure** oggetto):
  ```json
  { "BaseOperationReply": { "OperationOK": true, "Error": null },
    "OperationReply":     { "GenericPayload": { "provinceStatus": "1", "...": "..." } } }
  ```
  - `BaseOperationReply.OperationOK !== true` -> errore con `BaseOperationReply.Error`.
  - altrimenti si legge `OperationReply.GenericPayload` (mappa piatta di stringhe).
  - Se `GenericPayload.provinceStatus` (parseInt) `!= 1`: il servizio della provincia **non ha licenza valida**; il legacy avvisa ("App temporaneamente disabilitata") e **non carica nessuna impostazione** (resta lo `userData` precedente) ma poi chiama comunque il callback di successo (`:63-66`). Il client nuovo deve bloccare.
- Dopo il caricamento, `userData` e' persistito per intero. Il payload e' "la configurazione della provincia" ed e' usato come feature flag di tutta l'UI.

#### 2.2.1 `GenericPayload`: tabella completa dei campi letti `[O]`

Tutti i campi sono opzionali: assente => default indicato. I flag sono confrontati con `== "1"` (stringa `"1"` o numero 1).
**Attenzione**: per i flag "menu" (gruppo C) il valore `"1"` significa **NASCONDI** la voce (nome campo = voce di menu, semantica = hidden).

**A. Gate, contatti e testi** (`:63-71, 86-95`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `provinceStatus` | int | - | deve valere `1`, altrimenti app disabilitata |
| `provinceAllowsSMS` | int `0/1` | (assente => trattato come consentito) | mostra campo cellulare per richiesta PIN (`parseInt == 1`, `Registrazione.js:584-607`) |
| `provinceAllowsEMail` | int `0/1` | idem | mostra campo e-mail |
| `LoginAdditionalInfo` | string (HTML) | - | testo aggiuntivo nella schermata PIN |
| `provincePrivacyStatement` | string (HTML percent-encoded) | - | informativa privacy: `decodeURIComponent` prima di mostrarla |
| `provinceRegistrationURLAddress`, `provinceRegistrationURLCaption` | string | fallback al tracker | link "come iscriversi" |
| `provinceMenuURLAddress`, `provinceMenuURLCaption` | string | fallback al tracker | link nel menu |
| `provinceMoreInfo` | string (HTML) | fallback al tracker | "maggiori informazioni" |
| `provinceHideEntityArchive` | `"1"` | - | se `"1"` nasconde i pulsanti "tutte" (storico) di donazioni, benemerenze, sospensioni, esami (`nascondiStoricoEntita`) |

**B. Lingua e branding** (`:73-84, 100-107`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `AllowUserLanguageSelection` | `"1"/"0"` | false | abilita selettore lingua (e `HandshakeLocalized`) |
| `UseLanguageFlags` | `"1"/"0"` | false | bandiere vs. sigle nel selettore |
| `NascondiBrandHeader` | `"1"/"0"` | **true** sull'app | nasconde il brand header |

**C. Visibilita' voci di menu** (valore `"1"` = nascondi) (`:190-268`)

| Campo | Voce | Default se assente |
|---|---|---|
| `Tesserino` | Tesserino | mostrata |
| `Sezione` | Dati sezione | mostrata |
| `Notifiche` | Notifiche | mostrata |
| `DatiUtente` | Dati utente | mostrata |
| `Prenotazioni` | Prenota prelievo (e prenota esami) | mostrata |
| `Appuntamenti` | Appuntamenti | **nascosta** (default invertito: voce aggiunta dopo) |
| `Donazioni` | Donazioni | mostrata |
| `Sospensioni` | Sospensioni | mostrata |
| `Benemerenze` | Benemerenze | mostrata |
| `EsitiEsami` | Esami / referti | mostrata |
| `Privacy` | Privacy | **nascosta** (default invertito) |
| `Modulistica` | Modulistica | mostrata |

La voce "Prenota esami" e' mostrata solo se `Prenotazioni` non e' nascosta **e** `AbilitaPrenotazioneEventiSanitari == "1"` (`LoadMenu.js:30-35`).

**D. Policy di cancellazione/modifica** (`:109-180`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `PermettiDonatoriNonCodificati` | `"1"/"0"` | false | solo webapp (prenotazione senza login); irrilevante per l'app |
| `ConsentiCancellazioneDaUtente` | `"1"/"0"` | false | interruttore generale: se falso nessuna cancellazione/modifica da app |
| `PermettiEliminazioneUtenteProposteConfermate` | `"1"/"0"` | false | puo' cancellare una proposta gia' confermata (codice `ESISTEPROPOSTACONFERMATA`) |
| `PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaAppuntamentoDiretto` | `"1"/"0"` | false | cancella appuntamenti creati da AVISNet in modalita' diretta (`ESISTEPRENOTAZIONEAVISNET(1)`) |
| `PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaPropostaPrenotazione` | `"1"/"0"` | false | idem in modalita' proposta (`ESISTEPRENOTAZIONEAVISNET(0)`) |
| `PermettiEliminazioneUtenteEventiSanitari` | `"1"/"0"` | false | cancella prenotazione esami da mobile |
| `PermettiEliminazioneUtenteEventiSanitariAncheAVISNet` | `"1"/"0"` | false | cancella prenotazione esami creata da AVISNet |
| `GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi` | int | 0 | giorni minimi di anticipo per cancellare un appuntamento aferesi |
| `TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoAferesi` | string | null | testo se oltre il limite |
| `GiorniLimiteAnticipoCancellazioneAppuntamentoEventiSanitari` | int | 0 | idem per esami |
| `TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoEventiSanitari` | string | null | |
| `MostraDescrizioneSospensione` | `"1"/"0"` | false | mostra la descrizione nelle sospensioni |

**E. Scelte personali e dati utente** (`:273-339, 410-456`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `InvioReferto`, `PrivacyGiornalino`, `PrivacyBenemerenze`, `PrivacyDatiPersonali`, `RinunciaBenemerenze`, `RinunciaRimborso` | `"1"/"0"` | false | visibilita' della riga in "Scelte personali" |
| `VociCustom` | `"1"/"0"` | false | carica le voci privacy custom (funzione non operativa nel legacy, vedi sez. 4.7) |
| `ConsideraDonazioniAnnullate` | `"1"/"0"` | false | **parametro inviato** a `Donatore.GetEntities` come `ConsideraDonazioniAnnullate` |
| `Disponibilita` | `"1"/"0"` | false | mostra riga "Disponibilita'" nei dati utente |
| `SceltePersonali` | `"1"/"0"` | **true** | mostra riga "Scelte personali" |
| `CasingSezione` | int `0..5` | 4 | casing dei nomi sezione (overview 6.5) |
| `EditRinunciaBenemerenze` | `"1"/"0"` | false | la rinuncia benemerenze e' modificabile |
| `EditInvioReferto` | `"1"/"0"` | false | l'invio referto e' modificabile |
| `EditDisponibilitaGiorni` | `"1"/"0"` | false | i giorni di disponibilita' sono modificabili |
| `EditTipoConvocazione` | `"1"/"0"` | false | il tipo convocazione e' modificabile |
| `RichiediPinPerVisionareEsami` | `"1"/"0"` | false | schermata di reinserimento PIN prima degli esami |
| `RitiroBenemerenzaVisibile` | `"1"/"0"` | false | mostra stato "ritirata/da ritirare" |
| `LinkAssociazione`, `NomeLinkAssociazione` | string | null | link con nome nel menu |

**F. Prenotazione donazioni/esami e messaggi** (`:341-408`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `ScambiaPrimiPassaggi` | `"1"/"0"` | false | ordine dei primi due passi: `false` = Tipo prelievo -> Sede; `true` = Sede -> Tipo (esami: Reparto <-> Sezione) |
| `AbilitaPrenotazioneEventiSanitari` | `"1"/"0"` | false | abilita prenotazione esami |
| `ConfermaPrenotazione` | string | testo "non configurata" | messaggio dopo prenotazione **confermata** (appuntamento diretto) |
| `ConfermaPrenotazionePropostaPrenotazione` | string | testo "non configurata" | messaggio dopo **proposta** di prenotazione |
| `MessaggioPreConfermaPrenotazione` | string (HTML percent-encoded) | assente | se presente: testo da leggere + checkbox "letto" prima di poter inviare (`decodeURIComponent`) |
| `SlotTemporaleNonTrovato` | string | testo di default | messaggio quando non ci sono mesi/settimane/giorni/fasce |
| `TestoPrenotazioneNonCodificati` | string | - | solo webapp |
| `TestoAlternativoPulsantePrenotaEsami` | string | null | etichetta alternativa del pulsante esami (webapp) |
| `TestoAlternativoAcconsentoTrattamentoDati` | string | null | testo alternativo consenso privacy |
| `LinkNewsletter` | string (URL con segnaposto `\|NOME\|`, `\|COGNOME\|`, `\|EMAIL\|`) | "" | dopo il primo login il client fa una `GET` fire-and-forget su questo URL sostituendo i segnaposto (`Registrazione.js:852-863`): iscrizione newsletter |

**G. Versioni e notifiche** (`:458-486`)

| Campo | Tipo | Default | Uso |
|---|---|---|---|
| `AppMinimumVersion` | int | -1 | versione minima (si usa il max con quella del tracker) |
| `AppSuggestedVersion` | int | -1 | versione suggerita |
| `IntervalloGiorniControlloAbilitazioneNotifiche` | int | 30 | ogni quanti giorni riproporre la richiesta permessi notifiche / ottimizzazione batteria |

- Incertezze `[?]`: se `GenericPayload` contiene chiavi non lette dal legacy (da ispezionare la risposta reale); tipo esatto dei flag (stringa vs numero); se `provinceAllowsSMS/EMail` assenti equivalgono a "consentito" (il legacy mostra i campi se non e' `0`).

---

## 3. Login e PIN

Servizio: `LoginWS.asmx` (dialetto B). Nessun metodo del login usa il timestamp-delta per la sua *prima* chiamata (usa `Timestamp:"00000000"` con PIN in chiaro).

### 3.1 `LoginWS.asmx/CreaUtente` - richiesta PIN (SMS/e-mail)

- Fonte: `Entities/Registrazione/Registrazione.js:727-795`.
- Request (`jsonString`): 

  | Campo | Tipo | Obbl. | Esempio | Note |
  |---|---|---|---|---|
  | `Nome` | string | si | `"Mario"` | |
  | `Cognome` | string | si | `"Rossi"` | |
  | `DataNascita` | date8 | si | `"19800131"` | da `DD/MM/YYYY` |
  | `Cellulare` | string | uno tra Cellulare/Mail | `"3331234567"` | stringa vuota `""` se non fornito (non `null`) `[O]` |
  | `Mail` | string | uno tra Cellulare/Mail | `"m@x.it"` | idem |
  | `Locale` | string | si | `"it-IT"` | |

  Il client richiede almeno uno tra cellulare e e-mail (`SpecificareRiferimentoPin`), e mostra i campi in base a `provinceAllowsSMS/EMail`.
- Response (`JSON.parse(d)`): `{OperationOK, Error, Warning}`:
  - `OperationOK == true`: `Warning = "IDSezione|Numero"` (chiave del donatore trovato/creato). Il client mostra "richiesta accettata, inserisci il PIN"; **il valore non viene poi usato per il login** (`idSezioneDaRegistrazione` e' scritta ma mai letta) `[O]`.
  - `OperationOK == false` e `Error` valorizzato: errore (es. dati non corrispondenti).
  - `OperationOK == false` e `Warning` valorizzato: avviso (testo da mostrare).
  - altro: errore sconosciuto.
- Effetto collaterale: il server invia un PIN all'utente (SMS o e-mail). Vale anche per utenti gia' esistenti ("che sia gia' presente o meno", commento a `:726`).
- `[?]`: rate limit/blocchi; validita' e lunghezza del PIN (la tastiera del legacy sopprime i caratteri non numerici: PIN **numerico** `[O]` `Registrazione.js:46-53`); come il server associa Nome/Cognome/DataNascita al donatore esistente; come si distingue "utente non trovato".

### 3.2 `LoginWS.asmx/AvisNetMobileLogin` - login con dati anagrafici (percorso "Registrazione")

- Fonte: `Common/caleidoglb.js:318-455` (`silentLogin`), chiamata da `Registrazione.js:892-954`.
- Quando: l'utente ha compilato i dati personali e ha ricevuto il PIN (`cognome` valorizzato nel form).
- Request (`jsonString`), caso **non salted** (primo login, `silentLogin(true, ...)`) `[O]`:

  | Campo | Tipo | Valore | Note |
  |---|---|---|---|
  | `Nome` | string | nome inserito | |
  | `Cognome` | string | cognome inserito | |
  | `Cellulare` | string\|null | cellulare o `null` | `null` se campo vuoto |
  | `Mail` | string\|null | e-mail o `null` | |
  | `DataNascita` | date8 | `yyyyMMdd` | |
  | `ReturnSalted` | bool | `true` | chiede di restituire il `saltedPassword` |
  | `ParamSalted` | bool | `false` | il `PIN` inviato e' in chiaro |
  | `PIN` | string | PIN digitato dall'utente, **in chiaro** | |
  | `Timestamp` | string | `"00000000"` | letterale, non e' un ts17 |
  | `Locale` | string | `"it-IT"` | |

  Esiste nel legacy anche un ramo alternativo con `IDSezione` (string), `Numero` (string), `ReturnSalted:false` al posto dei dati anagrafici (`caleidoglb.js:342-348`): **non e' mai raggiunto** perche' le variabili globali `idSezione`/`numero` non sono mai valorizzate (`Registrazione.js:8-9,922`). `[O]`
- Request, caso **salted** (`silentLogin(false, ...)`): `ParamSalted:true`, `PIN = b64_sha512(saltedPassword + Timestamp)`, `Timestamp = ts17`. **Non e' mai usato** con credenziali valide: l'unico chiamante con `nonsalted=false` e' `silentShortLogin` all'avvio, in un ramo praticamente irraggiungibile (3.3). `[O]`
- Response (`JSON.parse(d)`): `{OperationOK, Error, Warning}`:
  - ok: `Warning = "IDSezione|Numero|saltedPassword"` (`split("|")`, indici 0,1,2). Il client salva `IDSezioneDonatore=[0]`, `NumeroDonatore=[1]`, `pin=[2]` (stringhe) e va al tesserino.
  - errore: `OperationOK == false`; `Error` testuale (mostrato come "Errore durante accesso al server: <Error>").
- Errori gestiti: eccezione di parsing -> `AttenzioneErroreSistema`; HTTP -> `ErroreDuranteAccessoServerLogin`; fallimento di GetTimestamp -> `ErroreDuranteAccessoServerTimestamp`.
- Nota `[O]`: prima di questa chiamata il client esegue comunque `ajaxGetTimestamp` (`caleidoglb.js:321`): scalda/salva il delta per le chiamate successive.

### 3.3 `LoginWS.asmx/AvisNetMobileShortLogin` - login "breve" con solo contatto + PIN (percorso "Ho gia' un PIN")

- Fonte: `Common/caleidoglb.js:458-573` (`silentShortLogin`), chiamata da `Registrazione.js:820-890`.
- Quando: l'utente sceglie "login" (salta i dati anagrafici) e inserisce cellulare **o** e-mail piu' il PIN.
- Request `[O]` (non salted, usato nel flusso reale):

  | Campo | Tipo | Valore |
  |---|---|---|
  | `Cellulare` | string\|null | cellulare o `null` |
  | `Mail` | string\|null | e-mail o `null` |
  | `ReturnSalted` | bool | `true` |
  | `ParamSalted` | bool | `false` |
  | `PIN` | string | PIN in chiaro |
  | `Timestamp` | string | `"00000000"` |
  | `Locale` | string | `"it-IT"` |

- Response: `{OperationOK, Error, Warning}`; ok: `Warning = "IDSezione|Numero|saltedPassword|nome|cognome|dataNascita"` (indici 0-5). Il client salva anche `nome`, `cognome`, `dataNascita` (formato `yyyyMMdd` `[I]`).
- Ramo "salted" (`ParamSalted:true`, startup silenzioso): invia `Cellulare:null, Mail:null` e `PIN = b64_sha512(pin+Timestamp)` **senza** `IDSezione/Numero` (`caleidoglb.js:462-471`): e' impossibile che il server identifichi l'utente. E' chiamato solo da `pageSpecificInitializationPart2` quando `userData` ha `pin/IDSezioneDonatore/NumeroDonatore` ma `userData` non e' stato riutilizzato prima: caso che il codice stesso scarta (`clearStoredSession`) prima di arrivarci. Considerarlo **codice morto**; la verifica credenziali all'avvio avviene implicitamente alla prima chiamata autenticata (`LoginOR`). `[O]`+`[I]`
- Dopo il login ok, se `LinkNewsletter` e' valorizzato, GET fire-and-forget (vedi 2.2.1-F).
- Dopo il login: `userData.username="username"`, `password="password"`, `privacyStatement=""` sono marcatori interni (non credenziali).

### 3.4 `LoginWS.asmx/Login` (legacy, non usato)

Costruito in `caleidoglb.js:16,32` (`webServiceLoginPath`); l'unico chiamante (`ajaxPerformRealLogin`) e' commentato come "mai usata" (`caleidoajax-1.0.0.js:545-589`). Body `{requestStr: <getRequestObject()>}` e risposta `LoginOperationReply`. **Non implementare.**

### 3.5 Sequenze

**Primo accesso, utente nuovo/senza PIN**

```
GET tracker -> scelta provincia -> POST Handshake (non localizzato)
[se AllowUserLanguageSelection] POST HandshakeLocalized {Language}
form dati personali (Nome, Cognome, DataNascita + privacy accettata) + scelta contatto
POST CreaUtente  -> (SMS/e-mail con PIN) ; Warning "idsez|num" (ignorabile)
utente digita PIN
POST GetTimestamp (scalda delta)
POST AvisNetMobileLogin {Nome,Cognome,Cellulare,Mail,DataNascita,ReturnSalted:true,ParamSalted:false,PIN,Timestamp:"00000000"}
   -> Warning "idsez|num|salted"  -> persistere IDSezioneDonatore, NumeroDonatore, pin=salted
POST SetDeviceID (token FCM) ; Donatore.GetEntities (tesserino)
```

**Accesso con PIN gia' in possesso**

```
... Handshake ... schermata "PIN" (cellulare/e-mail + PIN)
POST AvisNetMobileShortLogin {Cellulare|Mail,ReturnSalted:true,ParamSalted:false,PIN,Timestamp:"00000000"}
   -> Warning "idsez|num|salted|nome|cognome|dataNascita"
```

**"PIN dimenticato" / sessione scaduta**: `LoginOR`/`LoginOperationReply` in errore -> il client apre "richiedi PIN" (`GoToRichiediPIN`), cancella il delta, e l'utente puo' ripetere `CreaUtente` + login. Il tasto "PIN dimenticato" porta ai dati personali (`GoToRegistrazioneDatiPersonali`).

**Logout** `[O]`: solo locale. `Logout.js` non chiama il server; `disconnessione()` cancella `userData`, `serverURL`, delta, contatore loading (`caleidoglb.js:673-685`) e porta a Registrazione. La registrazione FCM sul server **non viene annullata** `[?]` (potrebbero arrivare push dopo il logout).

---

## 4. Donatore, tesserino e dati utente

Entita' `Donatore` -> `DonatoreWS.asmx` (dialetto D). Tesserino e Dati utente usano la **stessa** chiamata.

### 4.1 `DonatoreWS.asmx/GetEntities`

- Fonte: `Entities/Tesserino/Tesserino.js:81-235`, `Entities/Donatore/Donatore.js:81-253`.
- Request `Argument`:

  | Campo | Tipo | Obbl. | Esempio | Note |
  |---|---|---|---|---|
  | `MaxRows` | int | si | `1` | |
  | `OrderByExpression` | string | si | `"IDSezione ASC"` | |
  | `StartPage` | int | si | `0` | 0-based |
  | `StartRow` | int\|null | si | `null` | |
  | `DonatoreKey` | object | si | `{"IDSezione":12,"Numero":3456}` | **interi** (`parseInt`) |
  | `ConsideraDonazioniAnnullate` | bool | no | `false` | da payload handshake |

- Response: `Result: array<Donatore>`; il client usa `Result[0]`; vuoto => "tesserino non presente".
- Campi letti di `Donatore` `[O]` (tutti stringhe salvo dove indicato; i vuoti possono essere `null`, `""` o "Nessun valore"):

  | Gruppo | Campi |
  |---|---|
  | Chiave | `IDSezione` (int), `Numero` (int), `IDSezioneTessera` (int) |
  | Tessera | `CodiceSezioneTessera`, `NumeroTessera` (mostrati come `Codice/Numero`), `StatoAssociativo`, `Sezione` (descrizione della sezione della tessera, e' una join), `SottoSezione`, `NumeroTesseraASL`, `CodiceAlternativo` |
  | Anagrafica | `Nome`, `Cognome`, `Sesso` (`"M"`/`"F"`), `DataNascitaXCG` (date8), `ComuneNascita` (formato `Descrizione (PR)`: il client divide all'ultima `(`), `Nazionalita`, `CodiceFiscale` |
  | Residenza | `IDTipoIndirizzoResidenza`, `ViaResidenza`, `NumeroResidenza`, `CAPResidenza`, `FrazioneResidenza`, `ComuneResidenza` (formato `Descrizione (PR)`) |
  | Domicilio | `IDTipoIndirizzoDomicilio`, `ViaDomicilio`, `NumeroDomicilio`, `CAPDomicilio`, `Frazione`, `ComuneDomicilio` (`Frazione` e' la frazione del domicilio) |
  | Contatti | `TelefonoCasa`, `TelefonoPortatile`, `TelefonoLavoro`, `Email` |
  | Lavoro/altro | `Occupazione`, `TitoloStudio`, `AziendaLavoro`, `ComuneAziendaLavoro`, `MedicoDiBase` |
  | Documento | `DocumentoTipologia`, `DocumentoNumero`, `DocumentoRilasciatoDa`, `DocumentoDataScadenzaXCG` (date8) |
  | Ruoli | `Collaboratore` (bool), `Consigliere` (bool) |
  | Gruppo sanguigno | `GruppoSanguigno`, `SottogruppoSanguigno`, `FattoreRH`, `Fenotipo`, `Kell`, `AltriAntigeniRari`, `DescrizionePlasmaAlFrazionamento` |
  | Riepilogo | `TotaleDonazioni` (int), `DataUltimaDonazioneXCG` (date8), `TipoUltimaDonazione`, `DataUltimoECGXCG` (date8), `DataUltimoEsameLaboratorioXCG` (date8) |
  | Scelte personali | `InvioReferto` (bool), `PrivacyGiornalino` (bool), `PrivacyBenemerenze` (bool), `PrivacyDatiSensibili` (bool; mostrata come "dati personali"), `ModalitaInvioGiornalino` (string), `RinuncioAlleBenemerenze` (bool), `RinuncioRimborso` (bool) |
  | Disponibilita' | `DisponibileLunedi` ... `DisponibileDomenica` (bool x7), `TipoConvocazione` (string `"0".."5"`), `DescrizioneTipoConvocazione`, `DescrizionePuntoPrelievoPreferito`, `DescrizionePuntoPrelievo`, `DescrizioneGruppoOrganizzato` |

- Regole di presentazione `[O]`:
  - Tesserino: numero = `CodiceSezioneTessera + "/" + NumeroTessera`; barcode = `"*" + CodiceFiscale + "*"` (asterischi = start/stop di **Code 39**; il legacy lo rende come testo con font barcode `#tesserinoBarcodeTop/Bottom`; nel client nativo generare un Code 39 vero) nascosto se `CodiceFiscale` assente.
  - Se `Sezione` manca nel risultato, il client chiama `SezioneWS.ReadByKey` (4.2).
  - `Sesso.toUpperCase() == "F"` => femmina, altrimenti maschio.
  - Il legacy accede a campi senza controllo null (`Nome.toProperCase()`, `Sesso.toUpperCase()`, `ComuneResidenza.substring`, `TipoUltimaDonazione.toProperCase()` se c'e' data): un client Kotlin deve essere null-safe `[?]` su tutti.
  - La riga "Punto prelievo preferito" legge `DescrizionePuntoPrelievo` invece di `...Preferito` per il testo (probabile bug del legacy: `Donatore.js:464`); idem "Gruppo organizzato" (`:475`). Verificare quali campi sono davvero valorizzati `[?]`.
- Errori: `errorFn` -> "tesserino non presente / errore ricerca donatore".

### 4.2 `SezioneWS.asmx/ReadByKey` (fallback del tesserino)

- Fonte: `Tesserino.js:144-159`.
- Request `Argument`: **un numero** (non un oggetto): `IDSezioneTessera` (int), es. `12`.
- Response: `Result` = `Sezione` o `null`. Campo letto: `Descrizione` (string). `Result == null` -> "sezione non trovata"; errore -> "sezione non raggiungibile". Altri campi di `Sezione`: vedi `20-` (Sezione).

### 4.3 Foto profilo

- **Lettura**: non documentata e non implementata.
- **Upload**: `DonatoreWS.asmx/SendDonatoreAvatar` (dialetto C) `[O]` `Common/FotoProfilo/ScattaFotoProfilo.js:154-200`.
  - Request: `{"AvatarImage": "<base64 JPEG senza prefisso data:>"}` + creds auto. L'immagine e' JPEG, qualita' 50, max 1024x1024, orientamento corretto (parametri della camera del legacy). Il prefisso `data:image/jpeg;base64,` va **tolto** ("il ws non lo vuole").
  - Response: envelope C; ok se `CheckCustomResponse`. `[?]`: limite di dimensione del body (ASMX `maxJsonLength` default 2 MB), formati accettati diversi da JPEG.

### 4.4 `DonatoreWS.asmx/SetDisponibilita` (dialetto C)

- Fonte: `Donatore.js:485-569`. Invocata ad **ogni** cambio di un giorno o del tipo convocazione: invia sempre lo stato completo.
- Request (+ creds auto):

  | Campo | Tipo | Esempio |
  |---|---|---|
  | `lunedi`, `martedi`, `mercoledi`, `giovedi`, `venerdi`, `sabato`, `domenica` | bool (minuscolo) | `true` |
  | `tipoConvocazione` | string | `"0"`..`"5"` |

  `tipoConvocazione` (`Donatore.html:616-621`): `0` Elenco telefonico, `1` E-Mail, `2` Lettera, `3` Etichette, `4` SMS, `5` Mobile.
  Modificabile solo se `EditDisponibilitaGiorni` / `EditTipoConvocazione` sono attivi.
- Response: envelope C; il client chiama `CheckCustomResponse`. Nessun campo specifico letto.
- `[?]`: effetto di `tipoConvocazione` quando non modificabile (il legacy lo invia comunque col valore corrente della select).

### 4.5 `DonatoreWS.asmx/SetInvioReferto` e `SetRinunciaBenemerenze` (dialetto C)

- Fonte: `Donatore.js:860-940`.
- Request: `{"InvioReferto": <bool>}` / `{"RinunciaBenemerenze": <bool>}` (+ creds auto).
- Response: letto solo `BaseOR.OperationOK`; se `!= true` alert con `BaseOR.Error`. `[?]` gli altri `LoginOR/MethodOR` non sono controllati dal legacy: controllarli tutti.
- Modificabili solo con `EditInvioReferto` / `EditRinunciaBenemerenze`. `PrivacyGiornalino`, `PrivacyBenemerenze`, `PrivacyDatiPersonali`, `RinunciaRimborso` sono **sola lettura** (checkbox disabilitati, `Donatore.js:674-722`).

### 4.6 `DonatoreCaricaAssociativaWS.asmx/GetCarichePerDonatore` (dialetto C)

- Fonte: `Donatore.js:1067-1144`. Request `{}` + creds auto.
- Response: `ListaCariche` `[O]` = oggetto con chiavi opzionali, ciascuna `array<string>` (descrizioni cariche): `Nessuno` ("non specificato"), `Sottosezione`, `Sezione`, `Provinciale`, `Regionale`, `Nazionale`. Una chiave assente/nulla = nessuna carica a quel livello. Il legacy usa `join(", ")`.

### 4.7 Diario e voci privacy

- **Diario**: `DonatoreNotaEsameDonazioneWS.asmx/GetEntities` (D). Argument `{MaxRows:100, OrderByExpression:"IDSezione ASC", StartPage:0, StartRow:null, IDSezioneDonatore:<int>, NumeroDonatore:<int>}`. `Result: array` con `DataXCG` (date8), `NotaRiga1` (string), `NotaRiga2` (string, opzionale) (`Donatore.js:256-321`).
- **Voci privacy custom** (`VociCustom == "1"`): il codice chiama `GetEntities(donatoreVocePrivacy, ...)` ma `donatoreVocePrivacy` **non e' definita in nessun file** (`Donatore.js:769`): nel legacy la funzione solleva `ReferenceError` e la sezione non funziona. Nome entita' presumibile `DonatoreVocePrivacy` -> `DonatoreVocePrivacyWS.asmx` con campo `DescrizioneVocePrivacy` `[I]`, non salvabile (le checkbox non hanno handler). **Fuori scopo v1**: ignorare `VociCustom`.

---

## 5. Appuntamenti

### 5.1 `DonatoreAppuntamentoWS.asmx/GetEntitiesCount` e `/GetEntities` (dialetto D)

- Fonte: `Entities/Appuntamenti/Appuntamenti.js:116-231` (vedi anche `:267-505`).
- Request `Argument` (identico per Count e GetEntities):

  | Campo | Tipo | Esempio | Note |
  |---|---|---|---|
  | `MaxRows` | int | `10` | cresce di 10 a ogni "carica altri" (`loadMoreRecords`) |
  | `OrderByExpression` | string | `"Data DESC"` | |
  | `StartPage` | int | `0` | |
  | `StartRow` | int\|null | `null` | |
  | `Prossimi` | int `1` / `-1` | `1` | `1` = appuntamenti futuri, `-1` = passati. **Non e' un booleano**: il client invia il numero. Il legacy testa `Argument.Prossimi ? ... : ...` ottenendo sempre il ramo "futuri" anche per `-1`: bug dell'etichetta `[O]` (`:130`). Tipo atteso lato server `[?]` (int firmato?) |
  | `IDSezioneDonatore` | int | `12` | |
  | `NumeroDonatore` | int | `3456` | |

- Response: `GetEntitiesCount.Result` = int; `GetEntities.Result = array<DonatoreAppuntamento>` (il client lo riordina localmente per vicinanza a oggi, `OrdinaAppuntamenti`).
- Campi letti `[O]`:

  | Campo | Tipo | Significato |
  |---|---|---|
  | `IDSezione`, `Numero` | int | chiave dell'appuntamento |
  | `Tipo` | int | vedi enum sotto |
  | `Passato` | bool | appuntamento trascorso |
  | `DataXCG` | date8 | giorno (assente => `00000000`) |
  | `OraXCG` | `HH:mm` | ora |
  | `Dove` | string | luogo ("nessun luogo" se assente) |
  | `Cosa` | string | attivita' |
  | `Mobile` | bool | creato da app mobile (aggiunge "(mobile)" al tipo) |
  | `ConEsame` | bool | appuntamento con esami associati |
  | `ConDonazione` | bool | per i passati: e' seguito da una donazione |
  | `IDSezioneEsame`, `NumeroEsame` | int\|null | chiave dell'esame collegato |
  | `IDSezioneDonazione`, `NumeroDonazione` | int\|null | chiave della donazione collegata |

- Enum `Tipo` `[O]` (`:267-409`):

  | Valore | Significato | Azione al tocco (`goToDestination`, `:429-505`) |
  |---|---|---|
  | 0 | none/non riconosciuto | errore "tipo non riconosciuto" |
  | 1 | appuntamento calendarizzato | passato: apre la donazione (`IDSezioneDonazione/NumeroDonazione`) o l'esame; futuro: apre Prenotazioni sull'appuntamento (se menu Prenotazioni non nascosto) |
  | 2 | appuntamento esami | passato: donazione o esame; futuro: PrenotazioniEsami (se `AbilitaPrenotazioneEventiSanitari`) |
  | 3 | convocazione senza appuntamento | non apribile |
  | 4 | proposta di appuntamento non ancora approvata (mobile) | Prenotazioni con `idSezione` prefissato `P_` (proposta) |
  | 5 | appuntamento in lista d'attesa | non apribile |
  | 6 | appuntamento approvato da proposta (mobile) | come 1 |
  | 7 | appuntamento approvato da convocazione | come 1 |
  | 8 | appuntamento approvato da lista d'attesa | come 1 |

  Differenza passato/futuro per l'icona: `Passato` + `ConDonazione`/`ConEsame`. I colori/icone sono scelte di UI del legacy.
- Il filtro "passati/futuri" e' solo la direzione di `Prossimi`; l'ordinamento server e' `Data DESC` e viene riordinato lato client.
- Errori: `errorFn` della `GetEntitiesCount` -> alert generico. `GetEntities` non passa un `errorFn` (il legacy non gestisce l'errore: resta in caricamento) `[O]`.

---

## 6. Prenotazioni (prenota prelievo)

Tutto il flusso usa `CalendarioDonatoreWS.asmx` (dialetto C, creds auto). Fonte: `Entities/Prenotazioni/Prenotazioni.js`. La pagina e' attivabile solo se il menu `Prenotazioni` non e' nascosto.

Flusso a passi (ordine dei primi due dipende da `ScambiaPrimiPassaggi`, vedi 2.2.1-F):

```
[GetPrenotazioneInfo (solo se si arriva da un appuntamento esistente)]
GetElencoTipiPrelievo -> GetElencoSediPrelievo     (ScambiaPrimiPassaggi=false: tipo poi sede)
GetElencoSediPrelievo -> GetElencoTipiPrelievo     (ScambiaPrimiPassaggi=true:  sede poi tipo)
GetMesiPerDonazione -> GetSettimanePerDonazione -> GetGiorniPerDonazione -> GetFasceOrariePerDonazione
-> (conferma, eventuale pre-conferma da leggere) -> PrenotaOrario
Gestione appuntamento esistente: CancellaPrenotazione | "sostituisci" (rientro nel flusso con SostituisciPrenotazioneEsistente=true)
```

Ogni risposta e' envelope C (`BaseOR/LoginOR/MethodOR`) piu' i campi specifici sotto. **Regola trasversale**: se `MethodOR.OperationOK == false` **e** `MethodOR.Error` contiene `|`, non e' un errore ma lo stato "esiste gia' una prenotazione/proposta/convocazione" (6.10) `[O]`.

### 6.1 `GetElencoTipiPrelievo`

- Request: `{"PuntoPrelievo": <idSede>?, "SostituisciPrenotazioneEsistente": <bool>}` (`PuntoPrelievo` solo se la sede e' stata scelta per prima).
- Response: `TipiPrelievo: map<string descrizione, string|int id>` (es. `{"Aferesi":"3","Sangue intero":"1"}`). Il client ordina le chiavi alfabeticamente. Mappa vuota => "nessun tipo prelievo disponibile".
- Fonte: `:418-526`.

### 6.2 `GetElencoSediPrelievo`

- Request: `{"IDTipoDonazione": <idTipo>?, "SostituisciPrenotazioneEsistente": <bool>}`. `IDTipoDonazione` solo se `ScambiaPrimiPassaggi == false` e il tipo e' stato scelto (`:327-329`).
- Response: `SediPrelievo: map<string descrizione, int idSede>`. Ordinare per chiave. Vuota => nessuna sede.
- Fonte: `:306-416`.

### 6.3 `GetMesiPerDonazione`

- Request:

  | Campo | Tipo | Note |
  |---|---|---|
  | `SedeDonatore` | id sede | da 6.2 |
  | `TipoDonazione` | id tipo | da 6.1 |
  | `StartDate` | date8 string | oggi (`moment().format("YYYYMMDD")`) |
  | `IDSezione`, `Numero` | string\|null | dell'appuntamento da sostituire (da URL), altrimenti `null` |
  | `Proposta` | bool | l'appuntamento da sostituire e' una proposta |
  | `SostituisciPrenotazioneEsistente` | bool | `true` solo in modalita' sostituzione |

- Response: `Mesi: map<string descrizione mese, id>` (id usato poi come `Month`). Vuota => "nessun mese disponibile" con testo `SlotTemporaleNonTrovato`. Formato di `id` `[?]` (probabile `yyyyMM` o indice).
- Fonte: `:564-624`.

### 6.4 `GetSettimanePerDonazione`

- Request: come 6.3 piu' `Month: <idMese come string>`.
- Response: `Settimane: map<string descrizione, string "yyyyMMdd-yyyyMMdd">` `[I]` (il client fa `split("-")` e passa i due estremi come inizio/fine). Vuota => nessuna settimana.
- Fonte: `:626-696`.

### 6.5 `GetGiorniPerDonazione`

- Request: `SedeDonatore`, `TipoDonazione`, `StartDate`, `EndDate`, `IDSezione`, `Numero`, `Proposta`, `SostituisciPrenotazioneEsistente` (come sopra).
  **Particolarita' `[O]`**: `StartDate`/`EndDate` sono i due estremi della settimana inseriti **senza virgolette** nell'handler `onclick` e quindi inviati come **numeri JSON** (es. `20261214`), mentre in 6.3 `StartDate` e' una stringa (`:700-712`). Riprodurre il tipo del legacy finche' non verificato `[?]` (probabile che il server accetti entrambi).
- Response: `Giorni: map<string descrizione, date8>`. Vuota => nessun giorno.
- Fonte: `:698-764`.

### 6.5-bis `GetFasceOrariePerDonazione`

- Request: `{"SedeDonatore", "TipoDonazione", "GiornoDonazione": "<date8 string>"}` (niente campi di sostituzione).
- Response: `FasceOrarie: map<string chiave, string valore>`. La **chiave e il valore** hanno la stessa struttura a 6 campi `[O]`:
  ```
  TipoCalendario|IDSezioneCalendario|NumeroCalendario|IDPPFOD|HH:mm|NumeroMacchina
      [0]              [1]                [2]           [3]    [4]      [5]
  ```
  Il testo da mostrare e' il campo `[4]` (ora); l'intero **valore** della mappa e' la selezione scelta e va "spacchettato" per `PrenotaOrario` (il legacy spacchetta il valore, mostra la chiave). Vuota => nessuna fascia.
- Fonte: `:766-823`, `:969-1011`.

### 6.6 `PrenotaOrario`

- Fonte: `:825-888`.
- Request:

  | Campo | Tipo | Origine |
  |---|---|---|
  | `SedeDonatore` | id | scelta 6.2 |
  | `TipoDonazione` | id | scelta 6.1 |
  | `GiornoDonazione` | date8 (string) | scelta 6.5 |
  | `IDPPFOD` | string | campo `[3]` della fascia |
  | `FasciaOraria` | string `HH:mm` | campo `[4]` |
  | `TipoCalendario` | string | campo `[0]` |
  | `IDSezioneCalendario` | string | campo `[1]` |
  | `NumeroCalendario` | string | campo `[2]` |
  | `NumeroMacchina` | string | campo `[5]` |
  | `IDSezione`, `Numero` | string\|null | appuntamento da sostituire |
  | `Proposta` | bool | |
  | `SostituisciPrenotazioneEsistente` | bool | |

  Tutti i campi della fascia viaggiano come **stringhe** (vengono letti da `<input type=hidden>.val()`).
  Se `MessaggioPreConfermaPrenotazione` e' valorizzato nel payload, l'invio e' abilitato solo dopo che l'utente spunta "ho letto" (logica solo client).
- Response `[O]`:
  - successo: `MethodOR.OperationOK == true`; il campo `MessaggioPrenotazione` **truthy** => prenotazione confermata (si mostra `ConfermaPrenotazione`); falsy/assente => e' una **proposta** (si mostra `ConfermaPrenotazionePropostaPrenotazione`). Tipo di `MessaggioPrenotazione` `[?]` (bool o stringa).
  - errore con `Error` contenente `|` -> stato prenotazione esistente (6.10).
  - altri errori: `MethodOR.Error` in alert.

### 6.7 `GetPrenotazioneInfo`

- Fonte: `:251-304`. Usato per aprire un appuntamento futuro dalla lista Appuntamenti.
- Request: `{"MobilePrenotazione": <bool>, "IDSezione": "<string>", "Numero": "<string>", "IsAferesi": true}` (`MobilePrenotazione = true` se la chiave aveva prefisso `P_` = proposta). Per gli esami: `IDSezione`/`Numero` int e `IsAferesi:false` (vedi `20-`).
- Response: `Messaggio: string` nel formato 6.10 (oppure, in caso di errore applicativo con pipe, `MethodOR.Error`).

### 6.8 `CancellaPrenotazione`

- Fonte: `:890-926`.
- Request: `{"IDSezione": "<string>", "Numero": "<string>", "Proposta": <bool>}` (`Proposta = true` solo se il codice era `ESISTEPROPOSTA`).
- Response: ok se `MethodOR.OperationOK == true`; altrimenti `MethodOR.Error` come testo. Dopo il successo torna al menu. Il server **ri-verifica** i flag di cancellazione/anticipo: il client mostra il pulsante solo se la policy lo consente, ma l'ultima parola e' del server.

### 6.9 Sostituzione ("Modifica prenotazione")

Rientro nel flusso 6.1-6.6 con `SostituisciPrenotazioneEsistente = true` e, a partire da `GetMesiPerDonazione`, `IDSezione`, `Numero`, `Proposta` dell'appuntamento da sostituire (nei passi 6.1/6.2 si invia solo `SostituisciPrenotazioneEsistente`) (`Prenotazioni.js:928-932`). Il server chiude/sostituisce la vecchia prenotazione in `PrenotaOrario`.

### 6.10 Stato "esiste gia' una prenotazione": formato e regole `[O]`

`MethodOR.Error` (o `Messaggio` per `GetPrenotazioneInfo`) = `CODICE|testo|yyyyMMdd|idSezione|numero|giorniLimite` (parti 3-6 opzionali: "solo per i server aggiornati"):

| Indice | Contenuto |
|---|---|
| 0 | `CODICE` (sotto) |
| 1 | testo esplicativo da mostrare all'utente |
| 2 | data dell'appuntamento futuro `yyyyMMdd` |
| 3, 4 | `IDSezione`, `Numero` dell'appuntamento (stringhe) |
| 5 | `giorniLimiteAnticipoCancellazione` (int; per gli esami invece `idReparto`) |
| 6 | (esami) `descReparto` |

Codici `[O]` (`Prenotazioni.js:173-203`) e regola di cancellabilita' lato client (richiede `ConsentiCancellazioneDaUtente == "1"`):

| Codice | Cancellabile se |
|---|---|
| `ESISTEPROPOSTA` | sempre (e `Proposta=true` nelle chiamate successive) |
| `ESISTEPROPOSTACONFERMATA` | `PermettiEliminazioneUtenteProposteConfermate` |
| `ESISTEPRENOTAZIONEAVISNET(0)` (da AVISNet, modalita' proposta) | `PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaPropostaPrenotazione` |
| `ESISTEPRENOTAZIONEAVISNET(1)` (da AVISNet, appuntamento diretto) | `PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaAppuntamentoDiretto` |
| `ESISTEPRENOTAZIONEMOBILE` | sempre |
| `ESISTECONVOCAZIONE` | l'intento e' **mai** (`permettiModifica=false`) ma nel legacy manca il `break` e il ramo cade nel `default` => `true` (bug, `:193-197`); nel client nuovo trattare come **non cancellabile** `[?]` |
| `ESISTEPRENOTAZIONE`, `ESISTEPRENOTAZIONEAVISNET` (legacy server non aggiornati), altri | `true` (il server verifichera') |

Limite di anticipo: se cancellabile e c'e' una data futura, l'azione e' bloccata quando `DaysBetween(oggi, data) < giorniLimite` (limite = campo [5] se presente, altrimenti `GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi` del payload), mostrando `TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoAferesi`. Nota: il legacy ha una condizione invertita per il fallback (`!isValued(g) && g >= 0`, `:205`): sostituire con "se il campo manca usare il payload".
Azioni disponibili all'utente: **Cancella** (`CancellaPrenotazione`) o **Modifica** (sostituzione, 6.9).

---

## 7. Donazioni

### 7.1 `DonazioneWS.asmx/GetEntitiesCount` e `/GetEntities` (dialetto D)

- Fonte: `Entities/Donazioni/Donazioni.js:73-244`.
- Lista: `Argument = {MaxRows:10(+10), OrderByExpression:"Data DESC", StartPage:0, StartRow:null, IDSezioneDonatore:<int>, NumeroDonatore:<int>, SoloUltimo:0}`.
- Ultima donazione: `MaxRows:1, OrderByExpression:"IDSezione ASC", ..., SoloUltimo:1, IDSezione: null, Numero: null` (nel legacy `parseInt(null)` = `NaN`, che `JSON.stringify` serializza come `null`).
- Dettaglio di una donazione: stessi parametri con `IDSezione`/`Numero` (int) della donazione e `SoloUltimo:0`.
- Campi di `Donazione` letti: `IDSezione` (int), `Numero` (int), `DataOraXCG` (`yyyyMMddHHmmss` `[I]`, assente => `00000000`), `DisplayPuntoPrelievo` (string), `DisplayTipoDonazione` (string).
- `userData.nascondiStoricoEntita == "1"` nasconde il link "tutte le donazioni".

---

## 8. Notifiche e registrazione del dispositivo

### 8.1 `MobileNotificaWS.asmx/GetEntities` (dialetto D)

- Fonte: `Entities/Notifiche/Notifica.js:148-255`. Entita' `MobileNotifica`.
- Request `Argument`:

  | Campo | Tipo | Esempio | Note |
  |---|---|---|---|
  | `OrderByExpression` | string | `"DataOraInvio DESC"` | |
  | `MaxRows` | int | `20` | |
  | `IDSezione` | int | `12` | **chiave del donatore** (qui si chiama `IDSezione`, non `IDSezioneDonatore`) |
  | `Numero` | int | `3456` | idem |
  | `DaData` | date8 string | `"20261203"` | oggi - 15 giorni |

  Niente `StartPage/StartRow` `[O]`.
- Response: `Result: array<MobileNotifica>`; campi letti: `Titolo` (string, non mostrato dal legacy), `Messaggio` (string), `DataOraInvioXCG` (date8 per la parte data), `Tipo` (int: `1` = sospensioni -> apre Sospensioni; `2` = benemerenze -> apre Benemerenze; altro = generica).
- Il legacy azzera il badge dell'icona (`FirebasePlugin.setBadgeNumber(0)`) all'apertura della pagina.

### 8.2 `MobileNotificaWS.asmx/SetDeviceID` (dialetto B, auth speciale)

- Fonte: `Core/pushNotification-1.0.0.js:61-171`. Chiamata a ogni caricamento pagina (`caleidostd.js:86-89`).
- Request (`jsonString`) `[O]`:

  | Campo | Tipo | Valore |
  |---|---|---|
  | `IDSezione` | string | `userData.IDSezioneDonatore` |
  | `Numero` | string | `userData.NumeroDonatore` |
  | `PIN` | string | `userData.pin` = **saltedPassword non hashato**, senza timestamp (eccezione al dialetto C) |
  | `IDDevice` | string | token FCM (`FirebasePlugin.getToken`) |
  | `UUID` | string\|null | `device.uuid` del plugin Cordova device `[I]`: su Android e' `Settings.Secure.ANDROID_ID`; null se assente |
  | `DeviceType` | int | `1` = iOS, `2` = Android |
  | `Locale` | string | lingua scelta |
  | `AppVersion` | string | `getVersionNumber()` (versionName) |
  | `HasNotificationsPermission` | bool | permesso notifiche concesso |
  | `IgnoreBatteryOptimization` | string\|bool\|null | Android: risultato del plugin `DozeOptimize` (stringa `"true"`/`"false"` `[I]`), `null` se non determinabile; iOS: `true` |

- Response: `JSON.parse(d)` -> `{OperationOK}`; il client logga l'esito, non blocca mai.
- `[?]`: uso di `UUID` per deduplicare i dispositivi dello stesso utente (mantenere lo stesso valore dell'app legacy, cioe' l'ANDROID_ID, per evitare duplicati dopo l'aggiornamento); tipo accettato per `IgnoreBatteryOptimization`; se il server revoca la registrazione al cambio utente; come disattivare le push al logout.

### 8.3 Ricezione push (FCM) `[O]`

`Core/pushNotification-1.0.0.js:2-59`: al `onMessageReceived` il client legge `data.body`/`data.title` (Android) oppure `data.aps.alert[.body|.title]` (iOS). Se c'e' un messaggio, dopo 3 s mostra un alert (titolo default "Notifiche Avis") e naviga alla pagina Notifiche. Non vengono lette altre chiavi di dati (nessun deep link tipizzato): il payload FCM contiene solo `title`/`body` `[?]` (verificare se il server invia anche `data`).
Richiesta permessi: all'avvio `grantPermission`; ogni `IntervalloGiorniControlloAbilitazioneNotifiche` giorni (default 30, prima volta 1 giorno dopo l'install) l'app ripropone permesso notifiche e (Android) esclusione dall'ottimizzazione batteria.

---

## 9. Lingua

### 9.1 `LanguageWS.asmx/GetLanguageDonatore` (dialetto C)

- Fonte: `Common/Language/caleidolanguage.js:369-427`.
- Request: `{"IDSezioneDonatore": <int>, "NumeroDonatore": <int>}` (**int**, sovrascrivono i default stringa) + creds auto.
- Response: `Language: string` (es. `"it-IT"`) oltre a `BaseOR/LoginOR/MethodOR`. Errori non bloccanti: "il metodo potrebbe mancare" su server non aggiornati (log e si ricade su lingua del browser/`it-IT`).

### 9.2 `LanguageWS.asmx/SetLanguageDonatore` (dialetto C)

- Request: `{"IDSezioneDonatore": <int>, "NumeroDonatore": <int>, "Language": "de-DE"}`. Errori solo loggati.
- Al cambio lingua il legacy: salva la lingua, rifà l'handshake (localizzato) e chiama questo metodo.

---

## 10. Riepilogo metodi v1

| # | URL relativo (`<serverRoot>WebServices/`) | Dialetto | Auth | Sezione |
|---|---|---|---|---|
| 1 | tracker `GET` | - | no | 1 |
| 2 | `LoginWS.asmx/GetTimestamp` | A | no | 2.1 |
| 3 | `HandshakeWS.asmx/Handshake` / `HandshakeLocalized` | A | no | 2.2 |
| 4 | `LoginWS.asmx/CreaUtente` | B | no | 3.1 |
| 5 | `LoginWS.asmx/AvisNetMobileLogin` | B | PIN in chiaro | 3.2 |
| 6 | `LoginWS.asmx/AvisNetMobileShortLogin` | B | PIN in chiaro | 3.3 |
| 7 | `DonatoreWS.asmx/GetEntities` | D | auto | 4.1 |
| 8 | `SezioneWS.asmx/ReadByKey` | D | auto | 4.2 |
| 9 | `DonatoreWS.asmx/SendDonatoreAvatar` | C | auto | 4.3 |
| 10 | `DonatoreWS.asmx/SetDisponibilita` | C | auto | 4.4 |
| 11 | `DonatoreWS.asmx/SetInvioReferto`, `SetRinunciaBenemerenze` | C | auto | 4.5 |
| 12 | `DonatoreCaricaAssociativaWS.asmx/GetCarichePerDonatore` | C | auto | 4.6 |
| 14 | `DonatoreNotaEsameDonazioneWS.asmx/GetEntities` | D | auto | 4.7 |
| 15 | `DonatoreAppuntamentoWS.asmx/GetEntitiesCount`, `GetEntities` | D | auto | 5.1 |
| 16 | `CalendarioDonatoreWS.asmx/GetElencoTipiPrelievo`, `GetElencoSediPrelievo`, `GetMesiPerDonazione`, `GetSettimanePerDonazione`, `GetGiorniPerDonazione`, `GetFasceOrariePerDonazione`, `PrenotaOrario`, `GetPrenotazioneInfo`, `CancellaPrenotazione` | C | auto | 6 |
| 17 | `DonazioneWS.asmx/GetEntitiesCount`, `GetEntities` | D | auto | 7.1 |
| 18 | `MobileNotificaWS.asmx/GetEntities` | D | auto | 8.1 |
| 19 | `MobileNotificaWS.asmx/SetDeviceID` | B | `saltedPassword` diretto | 8.2 |
| 20 | `LanguageWS.asmx/GetLanguageDonatore`, `SetLanguageDonatore` | C | auto | 9 |
