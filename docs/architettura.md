# Architettura

Gradle multi-modulo, package radice `dev.avisnet.next`.

```
:app  ──►  :data  ──►  :core:protocol
Compose     OkHttp, sessione,     protocollo ricostruito,
Android     repository            Kotlin/JVM puro
```

## `:core:protocol`

Il dialetto del backend ASP.NET: tracker e handshake, calibrazione dell'orologio del server, firma delle richieste,
busta `{"d": ...}`, API tipizzate e parser. Non fa rete: chi lo usa fornisce un `HttpPort`. `AvisClient` calibra
l'orologio una volta sola e ritenta **una** volta se le credenziali sono rifiutate (orologio spostato).

## `:data`

- `OkHttpHttpPort`: solo HTTPS, nessun redirect, ritentativo, cookie o cache; tetto di 4 MiB per risposta.
- `DataResult` / `DataError`: l'unico punto in cui le eccezioni diventano errori da mostrare.
- Sessione dietro l'interfaccia `SessionStore` (provincia e credenziali, mai il PIN). Un accesso alla volta; il logout
  vince su un accesso ancora in corso.
- Un repository per area; `DataLayer` è l'unica radice di composizione, una istanza per processo.
- La superficie pubblica non consegna le credenziali e non permette di firmare richieste.

### Scritture sul server

`book`, `cancel`, le scelte personali e la registrazione del dispositivo:

1. richiedono `@OptIn(ServerStateChange::class)`;
2. stanno dietro interruttori separati di `DataConfig`, spenti per default;
3. vanno una alla volta: una seconda chiamata torna `AlreadyInProgress`;
4. per le prenotazioni **non si ritentano mai**. Un guasto dopo l'invio è *ambiguo*: l'app lo dice e fa rileggere gli
   appuntamenti prima di riproporre.

## `:app`

- `AppModel` è l'unico `ViewModel`, con stato `Starting / SignedOut / SignedIn`.
- `DonorModel` tiene i dati di una sola sessione e si butta all'uscita: nessuna schermata di un account passa al
  successivo.
- `Loader` è una lettura osservabile, una richiesta alla volta. I dati si rileggono al ritorno in primo piano dopo 15
  minuti; una lettura fallita non si ripete da sola.
- `Backend` è l'interfaccia verso i dati (`DataLayerBackend` vero, `FakeBackend` nei test). Niente libreria di DI:
  compone `AvisApplication`.
- `UpdateCheck` confronta l'ultima release su GitHub con la versione installata (vedi
  [Sicurezza e privacy](sicurezza-privacy.md#verso-github)). Non dipende dalla sessione e non passa dal server AVIS.
- `SourceGuardTest` vieta nei sorgenti, fuori dallo store della sessione, l'accesso alle credenziali e la costruzione
  diretta dei client del protocollo. Protegge dagli errori, non da codice scritto apposta.
