# AVISNet Native

[![CI](https://github.com/TherBanana/AVISNet-Native/actions/workflows/ci.yml/badge.svg)](https://github.com/TherBanana/AVISNet-Native/actions/workflows/ci.yml)
[![Licenza Apache 2.0](https://img.shields.io/badge/licenza-Apache%202.0-blue)](LICENSE)

Client Android nativo (Kotlin, Jetpack Compose, Material 3) per i donatori AVIS, al posto dell'app ufficiale in WebView.

> **Progetto personale, non ufficiale.** Non è affiliato né approvato da AVIS o Caleidoscopio. Usa il backend esistente
> con le credenziali del donatore.

<p>
  <img src="docs/assets/screenshots/card-light.png" width="240" alt="Tessera">
  <img src="docs/assets/screenshots/agenda-chiaro.png" width="240" alt="Agenda">
  <img src="docs/assets/screenshots/booking-riepilogo.png" width="240" alt="Riepilogo della prenotazione">
</p>

## Scaricare

L'APK firmato è nella pagina delle [release](https://github.com/TherBanana/AVISNet-Native/releases), per Android 8.0 o
successivo. Per controllare che sia quello compilato da questo repository:

```
sha256sum -c SHA256SUMS
gh attestation verify AVISNet-Native-<versione>.apk -R TherBanana/AVISNet-Native
apksigner verify --print-certs AVISNet-Native-<versione>.apk
```

L'impronta SHA-256 del certificato di firma è `df954a695cc206337e2493ae388e27b48019d7f365037d282e69154a242ffe7e`.

### Aggiornamenti

- **Dall'app:** Profilo → Informazioni sull'app → "Controlla ora", oppure accendi il controllo giornaliero. L'app avvisa
  e apre la pagina della release: l'APK si scarica e si installa a mano. (Dalla versione 0.12.0.)
- **Con [Obtainium](https://github.com/ImranR98/Obtainium)**, che scarica e aggiorna le app dalle loro release: "Aggiungi
  app", incolla `https://github.com/TherBanana/AVISNet-Native` e conferma.

Gli aggiornamenti si installano sopra la versione presente, senza perdere l'accesso, perché la firma è la stessa.

## Segnalare un problema

Vedi [SUPPORT.md](SUPPORT.md): quale modulo usare, e cosa va chiesto invece alla tua AVIS. Le issue sono pubbliche:
niente dati personali.

## Build

```
gradlew.bat test                   # tutti i test (./gradlew su Linux e macOS)
gradlew.bat :app:assembleDebug     # APK di prova
```

Serve un JDK 21, e l'Android SDK solo per `:app`. Prenotazioni e scelte modificano dati veri nelle release; nelle build di
sviluppo l'invio è spento: vedi [Compilare e provare](docs/build.md).

## Documentazione

Sul [sito del progetto](https://therbanana.github.io/AVISNet-Native/) o in [`docs/`](docs/index.md): architettura, scelte, sicurezza e
privacy, design, stato e contratto API.

## Contribuire

Vedi [CONTRIBUTING.md](CONTRIBUTING.md) e il [codice di condotta](CODE_OF_CONDUCT.md). I problemi di sicurezza si
segnalano in privato: [SECURITY.md](SECURITY.md).

## Sostieni il progetto

Se l'app ti è utile, puoi sostenere chi la sviluppa con [GitHub Sponsors](https://github.com/sponsors/TherBanana). È del tutto facoltativo. Non è una donazione ad AVIS.

## Licenza

[Apache 2.0](LICENSE). Il font Hanken Grotesk ha la sua [licenza OFL](app/licenses/HankenGrotesk-OFL.txt). La licenza non
concede nomi o marchi di terzi (vedi [NOTICE](NOTICE)).
