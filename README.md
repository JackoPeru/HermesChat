# HermesChat

App Android nativa (Kotlin + Jetpack Compose, zero WebView) per chattare col **gateway Hermes** self-hosted, in stile ChatGPT: lista sessioni reali del server (le stesse di CLI/desktop), streaming token-per-token, markdown/code block con copia, media dal media proxy, cache locale per rileggere offline.

## Perchè esiste
Sostituisce `ai.nousresearch.hermes.mobile` (beta) e l'uso-chat di HermesHub. Parla direttamente con `api_server.py` del gateway: `GET /api/sessions`, `POST /api/sessions/{id}/chat/stream` (SSE con `continue_on_disconnect` → i run completano anche se l'app muore), `POST /v1/runs/{id}/stop`, media da `/v1/media/...`.

## Setup (prima avvio)
1. Tailscale attivo sul telefono (il gateway vive su `hermes.<tailnet>.ts.net:8642`).
2. All'avvio inserisci Base URL e chiave API (è il `API_SERVER_KEY` del gateway).
3. Fine: le sessioni del tuo Hermes compaiono subito.

Test rapido da adb:
`adb shell am start -n com.hermes.chat/.MainActivity --es base_url "http://hermes.tail85940c.ts.net:8642/" --es token "<chiave>"`

## Build
```
./gradlew assembleDebug testDebugUnitTest
```
I unit test JVM rigiocano trace SSE reali del gateway (`app/src/test/resources/stream_ping.sse`).

## Release e aggiornamenti
Stesso identico flusso delle altre app di Matteo (Hermes-Studio/UniNote): `release.yml` (workflow_dispatch) costruisce l'APK firmato con keystore stabile, pubblica una GitHub Release e scrive+firma `updates/latest.json`; l'updater in-app (`AppUpdateManager`) controlla il feed e propone l'update. `versionCode` = run number di Actions +100.

Chiavi (mai nel repo): keystore `~/.hermes/keys/hermeschat.jks` (secrets `HERMESCHAT_KEYSTORE_*`) e chiave ECDSA del feed `~/.hermes/keys/hermeschat-update-sign.key` (secret `HERMESCHAT_UPDATE_SIGN_KEY_B64`; la pubblica è nel client, fail-closed).

## Cosa non è (per ora)
Niente notifiche push, voice mode, UI estesa dei tool, approvals interattive. Il protocollo del gateway li supporta già; sono il milestone 2.
