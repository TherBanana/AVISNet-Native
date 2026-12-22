# AVISNet Mobile - Contratto API: panoramica

Documento ricostruito **staticamente** dal JavaScript dell'app legacy Cordova+jQuery Mobile
(`reference/legacy-www`). Nessuna chiamata di rete e' stata eseguita verso tracker o server provinciali.
Il backend non e' documentato: tutto cio' che non e' marcato `[O]` va verificato con una chiamata reale
(vedi `99-open-questions.md`).

## Legenda e convenzioni

| Marca | Significato |
|---|---|
| `[O]` | OSSERVATO direttamente nel codice JS (la fonte e' indicata come `file:riga`). |
| `[I]` | INFERITO dal comportamento del client o da convenzioni ASP.NET/ASMX. Probabile, non certo. |
| `[?]` | Dubbio aperto: serve una chiamata reale o un confronto col server. |

- I percorsi dei file sono relativi a `reference/legacy-www/`. I numeri di riga si riferiscono ai file cosi' come estratti dall'APK.
- Identificatori, nomi di campo e nomi di metodo sono riportati **esattamente** come nel JS (maiuscole incluse; il backend e' .NET e le chiavi JSON sono case-sensitive per i client tipizzati: non normalizzare).
- Tipi "dedotti": `string`, `int`, `bool`, `date8` (`yyyyMMdd`), `ts17` (`yyyyMMddHHmmssSSS`), `object`, `array<T>`, `map<string,string>`.
- Gli esempi usano dati sintetici, mai dati reali.

File della documentazione:

- `00-overview.md` (questo file): architettura, trasporto, autenticazione, envelope, errori, timestamp, convenzioni.
- `10-v1-endpoints.md`: endpoint del perimetro v1 (tracker, handshake, login/PIN, tesserino/donatore, appuntamenti, prenotazioni, donazioni, notifiche).
- `20-v2-endpoints.md`: priorita' 2 (esami, benemerenze, sospensioni, sezione, modulistica, registrazione web senza login, prenotazione esami).
- `99-open-questions.md`: incertezze, rischi e piano di verifica con chiamate reali.

---

## 1. Architettura a due livelli: tracker e server provinciale

```
App --GET--> Tracker JSON (unico, globale)           elenco province + stato globale + versioni app
App --POST-> Server provinciale (uno per provincia)  tutti i web service ASMX
App --GET--> Server provinciale /Client/...aspx      download dei moduli
```

### 1.1 Tracker `[O]`

- URL di produzione: `https://support.caleidoscopio.it/tracker/AVISNetMobile.json` (`Common/caleidourl.js:17-19`).
  Esiste un URL di test (`https://support.caleidoscopio.it:8020/AVISNetMobile/`, `caleidourl.js:12`) attivo solo con `testMode=true`: NON usarlo.
- Chiamata: `GET <trackerLocation>?ts=<moment().format("YYYYMMDDHHmmSS")>` (`Common/caleidoglb.js:136,142`). Il parametro `ts` e' solo un cache-buster
  (nota: `SS` in moment sono le centesimi di secondo, non i secondi: irrilevante, basta un valore sempre diverso).
- La risposta viene letta con `JSON.parse(data)` con fallback a oggetto gia' parsato (`caleidoglb.js:146-150`): il server puo' servirla sia come `application/json` sia come testo.
- Prima del tracker il client controlla `navigator.onLine` (`checkOnline`, `caleidolib.js:1017-1032`). In caso di errore ritenta ogni 5 s (`caleidoglb.js:285-292`).

Struttura `[O]` (solo i campi realmente letti):

| Percorso | Tipo | Uso | Fonte |
|---|---|---|---|
| `trackerStatus` | int | `!= 1` => disservizio globale di instradamento, mostra `trackerMessage` e ritenta dopo 5 s | `caleidoglb.js:152-157` |
| `trackerMessage` | string | testo del disservizio | idem |
| `avisNetMobile.appStatus` | int | `!= 1` => app disabilitata, mostra `appMessage`, ritenta | `caleidoglb.js:162-170` |
| `avisNetMobile.appMessage` | string | testo | idem |
| `avisNetMobile.appMinimumVersion` | int (anche stringa numerica) | versione minima app (vedi 1.3) | `caleidostd.js:361` |
| `avisNetMobile.appSuggestedVersion` | int | versione suggerita | `caleidostd.js:362` |
| `avisNetMobile.provinces[]` | array<Provincia> | elenco province selezionabili | `caleidoglb.js:173` |

`Provincia` `[O]`:

| Campo | Tipo | Uso | Fonte |
|---|---|---|---|
| `provinceId` | string | chiave stabile della provincia (salvata come `provinciaScelta`; usata anche come chiave di traduzione) | `caleidoglb.js:200`, `Registrazione.js:1116` |
| `provinceName` | string | nome; usato come chiave di traduzione e fallback | `caleidolanguage.js:160` |
| `provinceName_<locale>` | string | nome localizzato (es. `provinceName_de-DE`) | `caleidolanguage.js:148` |
| `provinceWebServiceRoot` | string (URL) | radice del server provinciale; vedi 1.2 | `caleidoglb.js:202` |
| `provinceLicenseStatus` | int | `1` ok; `2` provincia non aderente a AVISNet Mobile; `3` provincia non aderente al software AVISNet. 2 e 3 bloccano la selezione con messaggio | `Registrazione.js:1228-1236` |
| `provinceAlertMessage`, `provinceAlertMessage_<locale>` | string | avviso mostrato alla selezione | `Registrazione.js:1123-1127` |
| `provinceAlertDate` | string, formato data ancora da verificare `[?]` | l'avviso e' mostrato se assente o se `isTodayOrPast` (parser `DD-MM-YYYY`/`DD/MM/YYYY`, `caleidolib.js:507-529`) | `Registrazione.js:1131` |
| `provinceAlertBlocking` | int (`1`=bloccante) | se `1` impedisce di proseguire | `Registrazione.js:1134` |
| `provinceAlertURL`, `provinceAlertURL_iOS`, `provinceAlertURL_Android` | string (URL) | se presenti, l'avviso diventa conferma con apertura link (store) | `Registrazione.js:1135-1160` |
| `provinceRegistrationURLAddress`, `provinceRegistrationURLCaption` | string | link "iscriviti" (duplicati anche nel payload handshake, che prevale) | `Registrazione.js:681-687` |
| `provinceMenuURLAddress`, `provinceMenuURLCaption` | string | link nel menu (idem) | `LoadMenu.js:81-88` |
| `provinceMoreInfo` | string (HTML) | testo "maggiori informazioni" (fallback del payload handshake) | `Registrazione.js:1399` |
| `registrazioneErroreHandshakeProvincia`, `..._<locale>` | string | testo personalizzato per errore handshake | `Registrazione.js:1312`, `caleidolanguage.js:175-199` |

Note `[O]`:

- Il controllo licenza al riavvio guarda `provinces[0].provinceLicenseStatus` e **non** la provincia scelta (`caleidoglb.js:211`): comportamento quasi certamente un bug. Il client nuovo deve usare la provincia scelta.
- Il nome localizzato segue la cascata: `provinceName_<lang>` -> dizionario(provinceId) -> dizionario(provinceName) -> `provinceId` (`caleidolanguage.js:135-173`).
- L'app mostra anche un "pallino di stato" per provincia: `GET provinceWebServiceRoot` con timeout 10 s; qualunque risposta 2xx = verde, errore/timeout = rosso (`Registrazione.js:1083-1104`). E' un ping sulla radice, non su un endpoint di health.

### 1.2 Composizione degli URL `[O]`

```
serverRootPath()  = provinceWebServiceRoot + "Server/"     (caleidoglb.js:53-59)
clientRootPath()  = provinceWebServiceRoot + "Client/"     (caleidoglb.js:45-51)
WS URL            = serverRootPath() + "WebServices/" + <NomeWS>.asmx + "/" + <Metodo>
                    es. https://<host>/<app>/Server/WebServices/HandshakeWS.asmx/Handshake
Per le entita' CRUD <NomeWS> = <Entity> + "WS"  (caleidolib.js:897-899)  es. DonatoreAppuntamento -> DonatoreAppuntamentoWS.asmx
```

`provinceWebServiceRoot` e' concatenato come stringa (nessuna normalizzazione dello slash): deve terminare con `/` `[I]`. Il client nuovo deve normalizzare.
La provincia scelta e il relativo URL sono persistiti (`serverURL`, `userData.provinciaScelta`); `clearStoredSession()` li cancella (`caleidoglb.js:680-685`).

### 1.3 Controllo versione app `[O]`

`CheckAppVersion` (`caleidostd.js:352-448`): si usa il **massimo** tra `trackerContents.avisNetMobile.appMinimumVersion` e `userData.AppMinimumVersion`
(handshake) come versione minima; idem per la suggerita. Se la versione installata (intero ricavato da `cordova.getAppVersion.getVersionNumber()`, `parseInt`) e' minore della minima: alert, redirect allo store,
disconnessione. Se minore della suggerita: avviso al massimo una volta ogni 7 giorni. Package Android: `it.caleidoscopio.avisnetmobile`
(`caleidostd.js:389`). Mapping versionName/versionCode -> numero confrontato `[?]`.

---

## 2. Trasporto HTTP

Tutte le chiamate ai web service sono `POST` con `Content-Type: application/json; charset=utf-8`, body JSON, `dataType: "json"`
(quindi `Accept: application/json, text/javascript, */*`) `[O]` (`caleidoajax-1.0.0.js:27-34,500-507,636-643`).

- Nessun header custom, nessun cookie/sessione, nessun `withCredentials` `[O]` (grep su `Core/Common/Entities`: nessun `setRequestHeader`/`headers:`/`xhrFields`). Il server e' **stateless** lato autenticazione: ogni chiamata porta le credenziali (sez. 4).
- I web service sono ASMX con `ScriptService` `[I]`: la risposta di successo e' `HTTP 200` con corpo `{"d": <valore>}`. Il tipo di `d` dipende dal metodo (sez. 3).
- Errori a livello HTTP (500, 404, timeout, rete): il client legacy legge solo `statusText`/`msg.message` (`caleidoajax-1.0.0.js:749-758`) e mostra un alert generico. Per un metodo ASMX che solleva eccezione non gestita e' tipico `HTTP 500` con `{"Message","StackTrace","ExceptionType"}` `[I]`. Il client nuovo deve distinguere: errore di rete/timeout, HTTP != 2xx, 2xx con envelope applicativo in errore (sez. 5).
- Timeout: nessuno impostato dal client legacy, tranne il ping di stato (10 s). `[O]`
- Il server provinciale puo' essere raggiungibile solo in HTTPS oppure anche HTTP: da verificare sugli URL reali, perche' Android >= 9 blocca il cleartext per default `[?]`.
- CSP della pagina: `default-src *`, nessuna limitazione di dominio `[O]` (`Registrazione.html:5`): non c'e' certificate pinning ne' allow-list lato app.

---

## 3. I quattro "dialetti" di chiamata

Il sistema non e' omogeneo: ci sono quattro convenzioni di request/response. Ogni endpoint in `10-` e `20-` indica il dialetto.

### Dialetto A - "plain" (nessuna autenticazione, body non incapsulato)

Usato da `LoginWS.asmx/GetTimestamp` e `HandshakeWS.asmx/Handshake[Localized]`.

- Request: body JSON diretto: `{}` oppure `{"Language":"it-IT"}`.
- Response: `{"d": ...}` dove `d` e' una stringa o un oggetto: il client legacy fa `typeof response.d == 'string' ? eval('(' + response.d + ')') : response.d` (`caleidoajax-1.0.0.js:36,510`).
  Il client nuovo deve gestire entrambe le forme **senza eval**: se `d` e' stringa, trattarla come JSON annidato da riparsare (per GetTimestamp vedi 4.5: puo' essere una stringa numerica "nuda").

### Dialetto B - "jsonString anonimo" (login, registrazione utente, device, chiamate senza credenziali automatiche)

Usato da `LoginWS.asmx/{CreaUtente,AvisNetMobileLogin,AvisNetMobileShortLogin}`, `MobileNotificaWS.asmx/SetDeviceID`, e da `customServerCall` (chiamate web non codificate).

- Request: `{"jsonString": "<STRINGA contenente un oggetto JSON>"}`. L'oggetto interno e' **serializzato in stringa** (doppia serializzazione): il campo `jsonString` e' una stringa JSON, non un oggetto.
  Esempio (valori sintetici):
  ```json
  {"jsonString":"{\n  \"Cellulare\": \"3331234567\",\n  \"Mail\": null,\n  \"ReturnSalted\": true,\n  \"ParamSalted\": false,\n  \"PIN\": \"1234\",\n  \"Timestamp\": \"00000000\",\n  \"Locale\": \"it-IT\"\n}"}
  ```
  Il client legacy usa `JSON.stringify(obj, null, 2)` (pretty print): il server accetta qualunque formattazione valida `[I]`. Su Safari il legacy applica un workaround (`replace("\\\\\\", "\\")`) per un triplo escape: non serve su un client nativo (`Registrazione.js:756`).
- Response: `{"d": "<STRINGA JSON>"}` -> `JSON.parse(response.d)` (`caleidoglb.js:394,506`, `Registrazione.js:760`, `pushNotification-1.0.0.js:151`) con forma:
  ```json
  { "OperationOK": true, "Error": null, "Warning": "..." }
  ```
  `Warning` e' usato come canale dati con campi separati da `|` (vedi login in `10-`).

### Dialetto C - "serverCall" (chiamate autenticate ai metodi custom: calendario, donatore, esami, lingua)

Funzione `serverCall(methodName, partialArgument, ...)` (`caleidoajax-1.0.0.js:598-674`), `methodName` = `<NomeWS>.asmx/<Metodo>`.

- Request: `{"jsonString": "<JSON string>"}`; l'oggetto interno e' l'unione di:

  | Campo | Tipo | Valore | Fonte |
  |---|---|---|---|
  | `IDSezioneDonatore` | string (!) | da `userData.IDSezioneDonatore`, **stringa** perche' ottenuta da `split("|")` | `caleidoajax-1.0.0.js:615`, `caleidoglb.js:410-412` |
  | `NumeroDonatore` | string (!) | idem | :616 |
  | `PIN` | string | `b64_sha512(userData.pin + Timestamp)` (sez. 4) | :617 |
  | `Timestamp` | ts17 | orologio server stimato (sez. 4.5) | :612,618 |
  | `Locale` | string | `ChosenLanguage()` es. `it-IT`, `de-DE` | :619 |
  | ...argomenti del metodo | vari | `partialArgument`; **sovrascrive** i campi con lo stesso nome | :622-626 |

  Gli argomenti specifici *sovrascrivono* i campi base: infatti `LanguageWS.asmx/GetLanguageDonatore` e `SetLanguageDonatore` inviano `IDSezioneDonatore`/`NumeroDonatore` come **int** (`parseInt`, `caleidolanguage.js:382-385,448-452`): il server accetta quindi sia stringa sia intero `[I]`.
  Se `userData` non ha `IDSezioneDonatore`, `NumeroDonatore` e `pin`, la chiamata non parte (`errorFn()`).
- Response: `{"d": "<STRINGA JSON>"}` -> `JSON.parse(response.d)` con envelope:
  ```json
  { "BaseOR":   {"OperationOK": true, "Error": null},
    "LoginOR":  {"OperationOK": true, "Error": null},
    "MethodOR": {"OperationOK": true, "Error": null},
    "...campi specifici del metodo..." : "..." }
  ```
  Tutti e tre devono avere `OperationOK == true` (`CheckCustomResponse`, `caleidoajax-1.0.0.js:710-734`).
  Eccezione importante: alcuni metodi usano `MethodOR.OperationOK=false` + `Error` con **pipe** come canale applicativo (prenotazione gia' esistente, vedi `10-` sez. Prenotazioni).

### Dialetto D - "CRUD/requestStr" (entita': GetEntities, GetEntitiesCount, ReadByKey, Create)

Libreria `Core/caleidorm-1.0.0.js`. URL: `<serverRoot>WebServices/<Entity>WS.asmx/<Operazione>` con `Operazione` in `GetEntities | GetEntitiesCount | ReadByKey | Create` (`caleidorm.js:2-18,42`).

- Request: `{"requestStr": "<JSON string>"}` (`caleidorm.js:45-47`). L'oggetto interno (da `getRequestObjectArgument`, `caleidoglb.js:583-628`):
  ```json
  { "LoginRequest": { "UserName": "12|3456", "Password": "<b64_sha512(pin+Timestamp)>", "Timestamp": "20261218101530123" },
    "Argument": { ...parametri dell'operazione... },
    "Locale": "it-IT" }
  ```
  - `UserName` = `IDSezioneDonatore + "|" + NumeroDonatore`.
  - `Password` = `b64_sha512(userData.pin + Timestamp)`; se pin o username mancano, `Password = ""`.
  - `Argument` e' omesso se non valorizzato (`isValued`); per `ReadByKey` e' direttamente la chiave (es. un numero `IDSezioneTessera`, `Tesserino.js:144`), non un oggetto.
  - `Locale` e' al **livello superiore**, non dentro `Argument`.
- Response: `{"d": ...}`; `d` stringa (-> riparsare) oppure oggetto:
  ```json
  { "BaseOperationReply":  {"OperationOK": true, "Error": null},
    "LoginOperationReply": {"OperationOK": true, "Error": null},
    "OperationReply": { "OperationReply": {"OperationOK": true, "Error": null},   // opzionale
                        "Result": <vedi sotto> } }
  ```
  Ordine di valutazione del client (`caleidorm.js:60-75`):
  1. `BaseOperationReply.OperationOK !== true` -> errore generico (`serverError: <Error>`).
  2. `LoginOperationReply.OperationOK !== true` -> errore credenziali: il client mostra "reinserisci PIN", **cancella il delta timestamp** (`glbStorage.removeItem(deltaTimestampSessionVar)`) e porta alla schermata di richiesta PIN (`GoToRichiediPIN`).
  3. se presente `OperationReply.OperationReply` e `.OperationOK !== true` -> errore applicativo.
  4. altrimenti `Result`.
  `Result`: `GetEntitiesCount` -> numero; `GetEntities` -> array di entita'; `ReadByKey` -> entita' (o `null`).
  Parametri di lista comuni a `GetEntities`/`GetEntitiesCount`: `MaxRows` (int), `OrderByExpression` (string stile SQL, es. `"Data DESC"`), `StartPage` (int, 0-based), `StartRow` (int|null), piu' filtri specifici dell'entita'.

Riepilogo dialetti:

| Dialetto | Endpoint tipici | Envelope request | Auth | Envelope response |
|---|---|---|---|---|
| A | GetTimestamp, Handshake | body diretto | nessuna | `d` stringa/oggetto |
| B | CreaUtente, AvisNetMobileLogin, AvisNetMobileShortLogin, SetDeviceID | `{jsonString}` | campi espliciti | `d` stringa -> `{OperationOK,Error,Warning}` |
| C | CalendarioDonatoreWS, DonatoreWS.Set*, LanguageWS, DonatoreEsameWS, ... | `{jsonString}` | auto (PIN hash) | `d` stringa -> `{BaseOR,LoginOR,MethodOR,...}` |
| D | `<Entity>WS` CRUD | `{requestStr}` | auto (LoginRequest) | `d` stringa/oggetto -> `{BaseOperationReply,LoginOperationReply,OperationReply}` |

---

## 4. Autenticazione, PIN e timestamp

### 4.1 Credenziali persistite dopo il login `[O]`

Dopo un login riuscito il client salva in `userData` (persistito in `localStorage`, `caleidoglb.js:7`):

- `IDSezioneDonatore` (string), `NumeroDonatore` (string): chiave del donatore (`Registrazione.js:866-867`).
- `pin` = **`saltedPassword`** restituita dal server (`Registrazione.js:869`): **non e' il PIN digitato**. Il PIN in chiaro non viene piu' conservato.
- `nome`, `cognome`, `dataNascita` (da ShortLogin), `provinciaScelta`, `province[]` (dal tracker), tutte le impostazioni del payload handshake.
- `username="username"`, `password="password"`: letterali fittizi usati solo come "sessione presente" dalle pagine (`Registrazione.js:840-841`, `Tesserino.js:48`). Non sono credenziali.

### 4.2 Come e' fatto il `saltedPassword` `[O]+[I]`

`Entities/Esami/Esami.js:99-101` verifica il PIN lato client:

```js
pinInserito = b64_sha512(pinInserito.concat(userData.IDSezioneDonatore + "|" + userData.NumeroDonatore));
if (pinInserito != userData.pin) ...  // "pin non valido"
```

Quindi `[I, ma coerente]`:

```
saltedPassword = b64_sha512( PIN_in_chiaro + IDSezioneDonatore + "|" + NumeroDonatore )
```

Vettore di test (sintetico): PIN `1234`, sezione `12`, numero `3456` -> input `123412|3456` ->
`ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A==`.

Il client Kotlin **deve comunque usare il `saltedPassword` restituito dal server al login** (`ReturnSalted: true`) come segreto persistito;
la formula serve per la schermata "reinserisci PIN per vedere gli esami" (`RichiediPinPerVisionareEsami`) e come cross-check. Se la formula non combaciasse col valore reale, fidarsi del valore del server `[?]`.

### 4.3 Firma di ogni chiamata autenticata `[O]`

```
Timestamp = ts17 dell'orologio server stimato (4.5)
PIN       = b64_sha512( saltedPassword + Timestamp )          // concatenazione di stringhe, UTF-8
```

Vettore di test: `saltedPassword` = il valore sopra, `Timestamp = 20261218101530123` ->
`9aOXmTVr83X3A+elvNKmgZnT+C2CGjs2eudABoj+7cjPr8Qrcj5hf1Aq87Oo0Qkm7eBMSrOTwrYc7J1/2i0LRA==`.
Con `pin="1234"` e ts `20261218101530123` il primo hash (senza salt) vale
`suQMJHVt1f2UXlKXNCmRRg/lb52tnNjtz6OEmr3EfjqsQt2mejPucmMRM+32h9invjAsOrBXq94GydBPCYNJjQ==` (utile solo come test dell'implementazione SHA-512).

### 4.4 `b64_sha512`: verifica effettuata `[O]`

`External/jshash/sha512.js` e `sha512.min.js` (le pagine caricano la `.min`) sono la libreria Paul Johnston v2.2 (`sha512.js:1-8`). Verificato **empiricamente** eseguendo `sha512.min.js`
in Node e confrontando con `crypto.createHash('sha512')` su 6 vettori (ASCII, vuoto, `è€` ed emoji, stringhe con `|`): **identico in tutti i casi**, self-test della libreria superato.

- Algoritmo: **SHA-512 standard (FIPS 180-2)**, nessuna variante.
- Codifica di ingresso: **UTF-8** (`str2rstr_utf8`, gestisce anche le coppie surrogate -> 4 byte UTF-8).
- Codifica di uscita: **Base64 standard** (alfabeto `A-Za-z0-9+/`), padding **`=`** (`b64pad = "="`, `sha512.min.js`), lunghezza fissa 88 caratteri, termina con `==`. Non e' URL-safe, nessun charset particolare.
- Esiste anche `hex_sha512` (esadecimale minuscolo) ma non e' usato per le credenziali.

Equivalente Kotlin: `Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(s.toByteArray(Charsets.UTF_8)))` (`android.util.Base64.NO_WRAP` equivalente).

### 4.5 Timestamp e delta col server `[O]`

`ajaxGetTimestamp` (`caleidoajax-1.0.0.js:20-58`):

1. Se in storage c'e' gia' `deltaTimestampSessionVar` lo riusa **senza chiamare il server** (cache indefinita).
2. Altrimenti `POST <serverRoot>WebServices/LoginWS.asmx/GetTimestamp` con body `{}` (dialetto A). `data = eval(response.d)` se stringa.
3. `serverTimestamp = moment(data, "YYYYMMDDHHmmssSSS")` (interpretato nel **fuso locale del dispositivo**), `clientTimestamp = moment()`.
   `delta = serverTimestamp.diff(clientTimestamp)` in **millisecondi** (puo' essere negativo). Salvato in storage.
4. Per ogni firma: `Timestamp = moment().add(delta).format("YYYYMMDDHHmmssSSS")` (`caleidoajax-1.0.0.js:612`, `caleidoglb.js:600`): 17 cifre `yyyyMMddHHmmssSSS`, ore 24h, millisecondi a 3 cifre.

Semantica `[I]`: la stringa e' l'**orologio a muro del server** (nel suo fuso). Il client la tratta come ora locale e calcola uno scarto, quindi il valore inviato e' sempre "ora a muro del server stimata". In Kotlin: parsare con `LocalDateTime`, calcolare `delta = serverLocal - LocalDateTime.now()`,
e inviare `LocalDateTime.now().plus(delta)` formattato `yyyyMMddHHmmssSSS`. Evitare `Instant`/fusi: reintrodurrebbe offset errati se il dispositivo ha fuso diverso dal server.

Rischi/incertezze `[?]`:
- Tolleranza del server sul timestamp (finestra di validita'): non nota. Nel codice commentato compare un errore contenente "scaduta" (`caleidoglb.js:264-266`): il server rifiuta timestamp scaduti; la gestione era cancellare il delta e ritentare. Il client nuovo deve fare lo stesso: su `LoginOR` fallito -> ricalcolare il delta una volta e ritentare prima di chiedere il PIN.
- Formato reale di `d` in GetTimestamp: se e' la stringa nuda `"20261218101530123"`, `eval` la trasforma in un numero a 17 cifre (> 2^53) con perdita di precisione sull'ultima cifra (ms); non ha effetto pratico. Gestire sia stringa nuda sia stringa tra virgolette JSON.
- Il delta nel legacy non scade mai (neanche al cambio fuso/ora legale) finche' non c'e' un errore di login. Consigliato: cache in memoria con ricalcolo ad ogni avvio.

### 4.6 Login: PIN in chiaro e flusso (riassunto)

Dettaglio in `10-v1-endpoints.md`. Sintesi:

1. L'utente sceglie la provincia (tracker) -> handshake.
2. `LoginWS.asmx/CreaUtente` (Nome, Cognome, DataNascita, Cellulare/Mail): il server invia un PIN via SMS/e-mail (anche per utenti gia' esistenti).
3. `AvisNetMobileLogin` (registrazione) o `AvisNetMobileShortLogin` (utente con PIN) con `ParamSalted:false`, `PIN` **in chiaro**, `Timestamp:"00000000"`, `ReturnSalted:true`.
   Risposta: `Warning = "IDSezione|Numero|saltedPassword[|nome|cognome|dataNascita]"`.
4. Da qui in poi solo `saltedPassword` firmato (4.3). Il PIN in chiaro non viene piu' inviato (eccezione: vedi 4.7).

### 4.7 Eccezione: `SetDeviceID` `[O]`

`MobileNotificaWS.asmx/SetDeviceID` invia `PIN: userData.pin` = `saltedPassword` **non hashato, senza Timestamp** (`pushNotification-1.0.0.js:117-128`), con `IDSezione`/`Numero` (non `IDSezioneDonatore`/`NumeroDonatore`). Convenzione di campi diversa dal dialetto C.

---

## 5. Gestione errori (decisione consigliata per il client nuovo)

| Livello | Segnale | Significato | Azione del legacy | Azione consigliata |
|---|---|---|---|---|
| Rete | timeout / DNS / connessione | server non raggiungibile | alert generico, retry ogni 5 s nei flussi di avvio | stato "offline" con retry manuale |
| HTTP | status != 200 | eccezione server / URL errato | `statusText` in alert | errore tecnico + dettaglio loggato (senza PIN) |
| Dialetto D `BaseOperationReply.OperationOK=false` | `Error` testo | errore generico server | alert `serverError: <Error>` | mostrare `Error` |
| Dialetto D `LoginOperationReply.OperationOK=false` | `Error` testo | credenziali/timestamp non validi | cancella delta, schermata PIN | 1 retry con delta ricalcolato; poi richiesta PIN |
| Dialetto D `OperationReply.OperationReply.OperationOK=false` | `Error` | errore applicativo | alert | mostrare `Error` |
| Dialetto C `BaseOR/LoginOR/MethodOR.OperationOK != true` | `Error` | idem, per livello | alert con prefisso diverso per livello (`CheckCustomResponse`) | idem |
| Dialetto C `MethodOR.Error` contiene `\|` | `CODICE\|testo\|...` | **non e' un errore**: stato "esiste gia' una prenotazione" (vedi `10-`) | pagina dedicata | parser dedicato |
| Dialetto B `OperationOK=false` | `Error` e/o `Warning` | errore login/registrazione | alert `Error`, per CreaUtente anche `Warning` | idem |
| Handshake `provinceStatus != 1` | payload | servizio provincia non abilitato (licenza) | alert "AppTemporaneamenteDisabilitata" e le impostazioni **non** vengono caricate | blocco con messaggio |

I messaggi `Error` sono testi in italiano (o localizzati col `Locale` `[I]`): non usarli come codici. Dalle stringhe commentate (`caleidoglb.js:259-266`) risultano sottostringhe come "disabilitato", "Password o username errati", "scaduta": spia che il server non fornisce codici d'errore strutturati `[I]`.

---

## 6. Convenzioni sui dati

### 6.1 Date e orari `[O]`

Nessun formato `/Date(...)/` di ASMX osservato nel codice: tutte le date arrivano gia' come **stringhe** (le entita' espongono accanto al campo la variante `...XCG`):

| Tipo | Formato | Esempi di campo | Note |
|---|---|---|---|
| `date8` | `yyyyMMdd` | `DataNascitaXCG`, `DataUltimaDonazioneXCG`, `DataXCG`, `DataInizioXCG`, `DataFineXCG`, `DataFinePrevistaXCG`, `DataEsecuzioneXCG`, `DataOraInvioXCG` (solo la parte data), `DocumentoDataScadenzaXCG` | |
| `datetime14` | `yyyyMMddHHmmss` `[I]` | `Donazione.DataOraXCG` | il client la parsa con `YYYYMMDD` (data) e `YYYYMMDDhhmmss` (ora); la `hh` minuscola e' un errore del legacy (moment non-strict la tollera): in Kotlin usare `HH` |
| `time5` | `HH:mm` | `DonatoreAppuntamento.OraXCG` | parsata con `"HH:mm"` |
| `ts17` | `yyyyMMddHHmmssSSS` | `Timestamp` richieste, risposta GetTimestamp | |

- **Valore "nessuna data"**: il client normalizza `null`/vuoto/assente a `"00000000"` prima del parsing (`Appuntamenti.js:157-162`, `Sospensioni.js:188-196`, `Donazioni.js:111-113`) e poi usa `moment(...).isValid()`: `00000000` => data non valida => "nessuna data". Gestire in Kotlin: `null`, `""`, `"00000000"` = assente.
  In `Sospensioni.js:385` si distingue una data valida da `00000000` con `parseInt(s.substr(0,1)) > 1` (le date valide iniziano per `2`): conferma che il sentinel e' una stringa di zeri `[O]`.
- Date in **richiesta**: `date8` `yyyyMMdd` (`StartDate`, `EndDate`, `DaData`, `DataNascita`, `DataNascitaNonCodificato`). `toNullableDate` converte da `YYYY-MM-DD` a `YYYYMMDD` (`caleidolib.js:488-494`).
- I fusi orari non compaiono mai: tutto e' ora a muro locale del server `[I]`.

### 6.2 Booleani e numeri `[O]`

- Campi delle entita': `true`/`false` JSON (`donatore.InvioReferto == true`, `Passato`, `Mobile`, `ConEsame`...).
- Flag del payload handshake: confrontati con `"1"` (`payload.X == "1"`): arrivano come stringa `"1"`/`"0"` o numero (il confronto `==` accetta entrambi) `[I]`.
- Chiavi `IDSezione`/`Numero`: nel legacy sono sempre passate con `parseInt(...)` verso le entita' (CRUD) e a volte come stringhe nei metodi custom. Il server accetta entrambe `[I]`; per i metodi custom (`Prenotazioni`) `IDSezione`/`Numero` vengono dall'URL e quindi viaggiano come stringhe, mentre `PrenotazioniEsami` usa `parseInt` per `GetPrenotazioneInfo` (`PrenotazioniEsami.js:119-120`).

### 6.3 Il valore "non valorizzato" `[O]`

`isValued(v)` (`caleidolib.js:543-552`) tratta come **assente**: `undefined`, `null`, `""`, la stringa `"null"`, la stringa `"undefined"` e **qualunque stringa che contenga "Nessun valore"**.
Il backend usa quindi un testo segnaposto "Nessun valore" nei campi vuoti `[I]`. Il parser Kotlin deve applicare la stessa regola a tutti i campi testuali mostrati.

### 6.4 Stringhe a campi separati da `|` `[O]`

Il backend incapsula dati strutturati in stringhe con separatore `|` (nessuna escape osservata):

| Dove | Formato |
|---|---|
| `AvisNetMobileLogin.Warning` | `IDSezione\|Numero\|saltedPassword` |
| `AvisNetMobileShortLogin.Warning` | `IDSezione\|Numero\|saltedPassword\|nome\|cognome\|dataNascita` |
| `CreaUtente.Warning` | `IDSezione\|Numero` |
| `MethodOR.Error` "prenotazione esistente" | `CODICE\|testo\|yyyyMMdd\|idSezione\|numero\|giorniLimite` (aferesi) / `...\|idReparto\|descReparto` (esami) |
| Chiavi/valori di `FasceOrarie` | `TipoCalendario\|IDSezioneCalendario\|NumeroCalendario\|IDPPFOD\|HH:mm\|NumeroMacchina` |
| `GetSedeFromDescrizione.Sedi[]` | `idSede\|descrizione` |

Un `|` dentro nome/cognome romperebbe il parsing: improbabile ma da tenere a mente `[?]`.

### 6.5 Testi HTML e URL-encoded `[O]`

- `privacyStatement` (da `provincePrivacyStatement`) e `MessaggioPreConfermaPrenotazione` sono **HTML percent-encoded**: il legacy applica `decodeURIComponent` prima di mostrarli (`Privacy.js:63`, `Registrazione.js:552`, `Prenotazioni.js:982`).
  Altri testi lunghi (`provinceMoreInfo`, `loginAdditionalInfo`, `Messaggio*`) sono inseriti con `.html(...)`: contengono HTML `[I]` (sanificare/renderizzare con cautela nel client nativo).
- I nomi in maiuscolo vengono resi con `toProperCase`, che nel legacy e' un **no-op** (`caleidolib.js:239-244`): il casing e' quello del server; `CasingSezione` (0..5) controlla il casing delle sezioni (0 invariato, 1 minuscolo, 2 prima maiuscola, 3 title case, 4 proper=invariato, 5 maiuscolo; default 4).

### 6.6 Lingua `[O]`

- `Locale` = `ChosenLanguage()`: `it-IT` (default), `de-DE`. Il ladino (`it-LA`) e' commentato "in stand-by" (`languageSelectorMarkup.html:6`).
- La scelta lingua e' modificabile solo se l'handshake ha `AllowUserLanguageSelection=="1"`.
- Il server persiste la lingua per donatore: `LanguageWS.asmx/GetLanguageDonatore`/`SetLanguageDonatore` (in `10-`).
- La prima chiamata di handshake in selezione provincia deve usare **sempre** `Handshake` non localizzato (esiste su tutti i server); `HandshakeLocalized` solo se `userData.AllowUserLanguageSelection == true` (`Registrazione.js:1213-1217,1248-1252`, `caleidoajax.js:496-498`).

---

## 7. Ciclo di vita e frequenze osservate (utile per dimensionare il client)

- A **ogni caricamento pagina**: handshake di refresh dopo 1 s (`caleidostd.js:83`) e registrazione dispositivo `SetDeviceID` (`caleidostd.js:86-89`). Nel client nativo bastano: handshake all'avvio e al cambio lingua; `SetDeviceID` all'avvio, a login e a `onNewToken` FCM.
- Il client legacy carica il tracker **a ogni avvio senza sessione**, ma con `userData` valido salta tracker e handshake e usa i dati persistiti (`caleidoglb.js:93-120`); i dati si riallineano con il refresh handshake.
- Pagine con paginazione "carica altri": `MaxRows += 10` e nuova richiesta completa con `StartPage=0` (`Appuntamenti.js:234-237`). `StartPage/StartRow` sono presenti ma non usati con valori diversi da `0/null` `[?]`.

---

## 8. Download di file (Client, non ASMX) `[O]`

Pagine `.aspx` sotto `<provinceWebServiceRoot>Client/`:

| Risorsa | Metodo | Parametri | Note |
|---|---|---|---|
| `Entities/Modulistica/ScaricaModulo.aspx` | GET | query `IdModulo` | `Content-Disposition: attachment` |

Vedere `20-v2-endpoints.md`.

---

## 9. Persistenza consigliata per il client nativo (derivata dal comportamento legacy)

- Persistere: provincia scelta (`provinceId` + `provinceWebServiceRoot`), `IDSezioneDonatore`, `NumeroDonatore`, `saltedPassword`.
  Il `saltedPassword` e' equivalente a una credenziale a lungo termine: va in storage cifrato (Android Keystore / EncryptedSharedPreferences o DataStore cifrato), **mai** in log.
- Non persistere il PIN in chiaro.
- Il legacy salva tutto lo `userData` (anche impostazioni handshake) in `localStorage` non cifrato e quindi incluso nel backup Android (il codice stesso cita "ripristino del backup android", `caleidoglb.js:101`): nel nuovo client escludere le credenziali dal backup.

