# AVISNet Mobile - Endpoint di priorita' 2

Legenda `[O]` / `[I]` / `[?]`, dialetti A-D e "creds auto": vedi `00-overview.md`. Percorsi relativi a `reference/legacy-www/`.
URL = `<serverRoot>WebServices/<WS>.asmx/<Metodo>` (POST) salvo indicazione.

Indice: 1 Esami e referti, 2 Benemerenze, 3 Sospensioni, 4 Sezione, 5 Modulistica, 6 Prenotazione esami, 7 Registrazione web senza login, 8 Privacy e Logout.

---

## 1. Esami e referti

### 1.1 `DonatoreEsameWS.asmx/GetElencoEsamiPerDonatore` (dialetto C)

- Fonte: `Entities/Esami/Esami.js` (funzione di caricamento lista).
- Request (+ creds auto):

  | Campo | Tipo | Valore |
  |---|---|---|
  | `MaxRows` | int | `0` (tutti) |
  | `OrderByExpression` | string | `"IDSezione ASC"` |
  | `StartPage` | int | `0` |
  | `StartRow` | int\|null | `null` |
  | `IDSezioneDonatore` | int | chiave donatore (override del default stringa) |
  | `NumeroDonatore` | int | idem |
  | `HasEsito` | bool | `true` (solo esami con esito) |
  | `TipologiaEsame` | int | `0` (tutte) |
  | `SoloUltimo` | int | `0` |

- Response: `ListaEsami: array` con elementi `{IdSezione, Numero, DataEsecuzioneXCG, DisplayDescrizionePuntoPrelievo}` `[O]`.
  **Attenzione al casing**: nella lista la chiave e' `IdSezione` (d minuscola), mentre in tutti gli altri punti `IDSezione`. Un client tipizzato deve accettare entrambi (`@JsonNames("IdSezione","IDSezione")`).
- `DataEsecuzioneXCG`: date8. `provinceHideEntityArchive == "1"` nasconde lo storico (resta solo l'ultimo).

### 1.2 `DonatoreEsameWS.asmx/GetElencoRefertiPerEsami` (dialetto C)

- Request: come 1.1 piu' `IDSezione` e `Numero` dell'esame (int) e `SoloUltimo` (int `0`/`1`: `1` = l'ultimo esame, senza id).
- Response: `RefertiEsame` `[O]`: il codice lo usa come **oggetto** con `IDSezione`, `Numero`, `DataEsecuzioneXCG`, `DescrizionePuntoPrelievo` e un array annidato `RefertiEsame[]` di `{NomeFile, NomeFileFirmato}` (nomi dei file PDF; `NomeFileFirmato` vuoto se manca la versione firmata). Contemporaneamente controlla `.length == 0`.
  Forma ambigua (oggetto vs array di un elemento): `[?]` verificare con risposta reale; nel parser Kotlin accettare entrambe.

### 1.3 Download del referto

Non documentato e non implementato: l'app non scarica i referti, che si leggono nell'app ufficiale.

---

## 2. Benemerenze

Entita' `DonatoreBenemerenza` -> `DonatoreBenemerenzaWS.asmx` (dialetto D), `GetEntitiesCount` + `GetEntities`. Fonte: `Entities/Benemerenze/Benemerenze.js`.

- Lista: `Argument {MaxRows:10(+10), OrderByExpression:"Data DESC", StartPage:0, StartRow:null, IDSezioneDonatore:<int>, NumeroDonatore:<int>, SoloUltimo:0}` Dettaglio: `MaxRows:1`, `OrderByExpression:"IDSezione ASC"` `[O]` (`Benemerenze.js:83,192`).
- Ultima: `SoloUltimo:1`; dettaglio: `IDSezione`/`Numero` della benemerenza.
- Campi letti: `DescrizioneBenemerenza` (string), `DataXCG` (date8), `Ritirata` (bool; usata solo se `RitiroBenemerenzaVisibile == "1"`), `IDSezione`, `Numero`.
- Visibilita': menu `Benemerenze`; la notifica con `Tipo == 2` apre questa pagina.

## 3. Sospensioni

Entita' `DonatoreSospensione` -> `DonatoreSospensioneWS.asmx` (D). Fonte: `Entities/Sospensioni/Sospensioni.js`.

- Request `Argument`: `{MaxRows, OrderByExpression:"DataInizio DESC", StartPage:0, StartRow:null, IDSezioneDonatore, NumeroDonatore}`; dettaglio con `IDSezione`, `Numero`.
- Campi: `DataInizioXCG`, `DataFineXCG`, `DataFinePrevistaXCG` (date8; `00000000` = non valorizzata), `DescrizioneSospensione` (mostrata solo se `MostraDescrizioneSospensione == "1"`), `IDSezione`, `Numero`.
- **Stato calcolato dal client** (non c'e' un campo di stato) `[O]`:

  | Stato | Condizione |
  |---|---|
  | `0` attiva | `(inizio < oggi e fine non valida)` oppure `(inizio < oggi e fine > oggi)` oppure `inizio == oggi` oppure `fine == oggi` |
  | `-1` attiva oltre la fine prevista | come "attiva" **e** `DataFinePrevistaXCG` valida e `< oggi` (testo localizzato "attiva ma quasi conclusa") |
  | `1` conclusa | non attiva e `inizio < oggi` |
  | `2` programmata | tutti gli altri casi (inizio futuro) |

  Fonte `Sospensioni.js:72-86` (`oggi` = inizio del giorno locale; "data valida" = diversa da `00000000`, il legacy testa anche `parseInt(s.substr(0,1)) > 1`).
- La notifica con `Tipo == 1` apre questa pagina.

## 4. Sezione

Entita' `Sezione` -> `SezioneWS.asmx` (D). Fonte: `Entities/Sezione/Sezione.js`.

- `GetEntities` Argument: `{MaxRows:1, OrderByExpression:"ID ASC", StartPage:0, StartRow:null, IDSezioneDonatoreAppartenente:<int>, NumeroDonatoreAppartenente:<int>}` (sezione di appartenenza del donatore).
- Campi: `Descrizione`, `CodiceNazionale`, `Indirizzo`, `DescrizioneComune`, `Cap`, `EMail`, `Telefono`, `Cellulare`, `Fax` (il legacy compone un link mappa con indirizzo+comune).
- `ReadByKey` (Argument = id numerico) e' usato dal tesserino: vedi `10-` 4.2.

## 5. Modulistica

Fonte: `Entities/Modulistica/Modulistica.js`.

- `MobileCategoriaDocumentoWS.asmx/GetEntities` (D): `Argument {MaxRows:100, OrderByExpression:"Descrizione ASC", StartPage:0, StartRow:null, SoloInUso:1}` -> `ID`, `Descrizione`.
- `MobileDocumentoWS.asmx/GetEntities` (D): `Argument {MaxRows:100, OrderByExpression:"Descrizione ASC", StartPage:0, StartRow:null, Visibile:1, IDMobileCategoriaDocumento:"<id string>"}` -> `ID`, `Descrizione`, `TipoRisorsa` (int: `1` = file scaricabile; altro = link esterno), `NomeFile` (se `TipoRisorsa` != 1 contiene l'URL).
  Nota `[O]`: `IDMobileCategoriaDocumento` e' inviato come **stringa**.
- Download file: `GET <clientRoot>Entities/Modulistica/ScaricaModulo.aspx?IdModulo=<ID>` -> file (`Content-Disposition: attachment; filename=...`).
- Il menu e' nascosto se `Modulistica == "1"` nel payload.

## 6. Prenotazione esami (eventi sanitari)

Attiva solo con `AbilitaPrenotazioneEventiSanitari == "1"` e menu `Prenotazioni` visibile. Servizio `CalendarioDonatoreWS.asmx` (dialetto C). Fonte: `Entities/PrenotazioniEsami/PrenotazioniEsami.js`. Struttura parallela a quella di `10-` sez. 6 (stessa gestione dei codici "prenotazione esistente" e cancellabilita'), ma:

| Metodo | Request (oltre alle creds auto) | Response (campi letti) |
|---|---|---|
| `GetPrenotazioneInfo` | `{IDSezione:<int>, Numero:<int>, IsAferesi:false}` | `Messaggio` (formato `10-` 6.10) |
| `GetElencoSezioniEsami` | `{IDReparto:<id>?, sostituisciPrenotazioneEsistente:<bool>}` | `SezioniEsami: map<descrizione,id>` |
| `GetElencoRepartiEsami` | `{IDSezioneEsami:<id>?, sostituisciPrenotazioneEsistente:<bool>}` | `Reparti: map<descrizione,id>` |
| `GetMesiPerEsami` | `{SezioneEsami, Reparto, StartDate:<date8>, Sostituisci...}` (senza IDSezione/Numero: `PrenotazioniEsami.js`) | `Mesi` (come donazioni) |
| `GetSettimanePerEsami` | come sopra + `Month` | `Settimane` |
| `GetGiorniPerEsami` | `{SezioneEsami, Reparto, StartDate, EndDate, ...}` | `Giorni` |
| `GetFasceOrariePerEsami` | `{SezioneEsami, Reparto, GiornoDonazione}` | `FasceOrarie` (stesso formato a 6 campi con `|`) |
| `PrenotaOrarioEsami` | `{SezioneEsami, Reparto, GiornoDonazione, IDPPFOD, FasciaOraria, TipoCalendario, IDSezioneCalendario, NumeroCalendario, NumeroMacchina, IDSezione, Numero, sostituisci...}` | `MethodOR.OperationOK` |
| `CancellaPrenotazioneEsami` | `{IDSezione:<int>, Numero:<int>}` | `MethodOR.OperationOK` |

- Casing `[O]` (`PrenotazioniEsami.js:308,434` vs `566,637,703,837`): `sostituisciPrenotazioneEsistente` (**s minuscola**) solo in `GetElencoSezioniEsami`/`GetElencoRepartiEsami`; `SostituisciPrenotazioneEsistente` (S maiuscola) negli altri metodi. Riprodurre esattamente; probabile case-insensitivity del deserializzatore ASMX, ma non verificato `[?]`.
- Stringa "prenotazione esistente" per esami: `CODICE|testo|yyyyMMdd|idSezione|numero|idReparto|descReparto`; codici `ESISTEPRENOTAZIONEMOBILE` e `ESISTEPRENOTAZIONE`. Cancellabilita': `ESISTEPRENOTAZIONEMOBILE` -> se `PermettiEliminazioneUtenteEventiSanitari`; `ESISTEPRENOTAZIONE` (creata da AVISNet) -> se `PermettiEliminazioneUtenteEventiSanitariAncheAVISNet`; limite anticipo `GiorniLimiteAnticipoCancellazioneAppuntamentoEventiSanitari` (testo: `TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoEventiSanitari`).
- `ScambiaPrimiPassaggi` scambia l'ordine tra Reparto e Sezione esami.
- Fonte del dettaglio esatto di ogni passo: `PrenotazioniEsami.js` (stessa struttura di `Prenotazioni.js`, funzioni omonime con suffisso `Esami`).

## 7. Registrazione web senza login (donatori non codificati)

Solo webapp (`isCordova == false`) e solo se `PermettiDonatoriNonCodificati == "1"`; **non e' parte dell'app mobile**. Usa `customServerCall` (dialetto C **senza** credenziali: nel `jsonString` ci sono solo `Locale` + argomenti, nessun `IDSezioneDonatore/NumeroDonatore/PIN/Timestamp`) `[O]` (`caleidoajax-1.0.0.js:677-708`).

- `CalendarioDonatoreWS.asmx/GetSedeFromDescrizione` `{descrizione}` -> `Sedi: array<string "idSede|descrizione">`.
- Stessi metodi calendario di `10-` sez. 6 e `20-` sez. 6, senza credenziali.
- `PrenotaOrario` / `PrenotaOrarioEsami` aggiungono: `CognomeNonCodificato`, `NomeNonCodificato`, `DataNascitaNonCodificato` (date8), `TelefonoNonCodificato`, `EmailNonCodificato`, `IDSezioneTesseraNonCodificato`.
- `CalendarioDonatoreWS.asmx/CancellaPrenotazioneDaCodiceCancellazione` `{NomeDonatore, CognomeDonatore, CodiceCancellazione}`.
- Per l'app mobile: non implementare. Registrazione = creazione PIN (`10-` sez. 3).

## 8. Privacy e Logout

- **Privacy**: nessuna chiamata dedicata; mostra `provincePrivacyStatement` dell'handshake (percent-decoded). Il consenso (`PrivacyDatiPersonali` ecc.) in Donatore e' sola lettura.
- **Logout**: solo locale, nessuna chiamata (vedi `10-` 3.5).
- **MenuPrincipale**: solo locale (visibilita' voci da payload).
