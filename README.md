# AVISNet Native

[![CI](https://github.com/TherBanana/AVISNet-Native/actions/workflows/ci.yml/badge.svg)](https://github.com/TherBanana/AVISNet-Native/actions/workflows/ci.yml)
[![Licenza Apache 2.0](https://img.shields.io/badge/licenza-Apache%202.0-blue)](LICENSE)

Client Android nativo (Kotlin, Jetpack Compose, Material 3) per i donatori AVIS, al posto dell'app ufficiale in WebView.

> **Progetto personale, non ufficiale.** Non è affiliato né approvato da AVIS o Caleidoscopio. Usa il backend esistente
> con le credenziali del donatore. Prima di distribuire l'app serve il consenso di Caleidoscopio e AVIS.

<p>
  <img src="docs/assets/screenshots/card-light.png" width="240" alt="Tessera">
  <img src="docs/assets/screenshots/agenda-chiaro.png" width="240" alt="Agenda">
  <img src="docs/assets/screenshots/booking-riepilogo.png" width="240" alt="Riepilogo della prenotazione">
</p>

## Build

```
gradlew.bat test                   # tutti i test (./gradlew su Linux e macOS)
gradlew.bat :app:assembleDebug     # APK di prova
```

Serve un JDK 17+, e l'Android SDK solo per `:app`. L'invio di prenotazioni e scelte al server è spento per default:
vedi [Compilare e provare](docs/build.md).

## Documentazione

Sul [sito del progetto](https://therbanana.github.io/AVISNet-Native/) o in [`docs/`](docs/index.md): architettura, scelte, sicurezza e
privacy, design, stato e contratto API.

## Contribuire

Vedi [CONTRIBUTING.md](CONTRIBUTING.md) e il [codice di condotta](CODE_OF_CONDUCT.md). I problemi di sicurezza si
segnalano in privato: [SECURITY.md](SECURITY.md).

## Licenza

[Apache 2.0](LICENSE). Il font Hanken Grotesk ha la sua [licenza OFL](app/licenses/HankenGrotesk-OFL.txt). La licenza non
concede nomi o marchi di terzi (vedi [NOTICE](NOTICE)).
