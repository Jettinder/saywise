# Saywise

Dettatura vocale in italiano per Android, in stile Wispr Flow: un cerchio sopra la tastiera, lo tocchi, parli, lo ritocchi e il testo compare nel campo in cui stai scrivendo. Il riconoscimento gira tutto sul telefono con Whisper (whisper.cpp): niente account, niente server, e l'app non ha il permesso INTERNET.

- Funziona in qualsiasi app, sopra la tastiera che usi già.
- La musica continua a suonare mentre detti.
- Il cerchio si trascina dove ti è comodo.
- I campi password sono esclusi.
- Il modello viene caricato in memoria solo mentre detti e liberato dopo 3 minuti di inattività.

Requisiti: Android 13 o successivo, processore arm64, circa 1 GB di RAM libera durante la dettatura (modello large-v3-turbo).

## Cosa scaricare

Dalla pagina [Releases](../../releases/latest):

| File | A cosa serve |
|---|---|
| `Saywise-0.12.apk` | l'app |
| [`ggml-large-v3-turbo-q8_0.bin`](https://github.com/Jettinder/saywise/releases/download/v0.9/ggml-large-v3-turbo-q8_0.bin) | il modello Whisper (874 MB), da copiare sul telefono (allegato alla release v0.9) |

Senza il modello l'app funziona lo stesso, ma usa un riconoscimento di riserva (Google sul dispositivo o Vosk) molto meno preciso.

L'APK è firmato con una chiave di debug: va bene per l'installazione manuale, non per il Play Store.

## Installazione via adb (consigliata)

Serve un PC con [platform-tools](https://developer.android.com/tools/releases/platform-tools) e il debug USB attivo sul telefono (Opzioni sviluppatore → Debug USB).

```bash
# 1. installa l'app
adb install -r Saywise-0.12.apk

# 2. copia il modello nella cartella dell'app
adb shell mkdir -p /sdcard/Android/data/it.voce.locale/files/models
adb push ggml-large-v3-turbo-q8_0.bin /sdcard/Android/data/it.voce.locale/files/models/

# 3. permessi: microfono, impostazioni con restrizioni, servizio di accessibilità
adb shell pm grant it.voce.locale android.permission.RECORD_AUDIO
adb shell appops set it.voce.locale ACCESS_RESTRICTED_SETTINGS allow
S=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
[ "$S" = "null" ] && S=""
adb shell settings put secure enabled_accessibility_services "${S:+$S:}it.voce.locale/it.voce.Dictation"
adb shell settings put secure accessibility_enabled 1

# 4. facoltativo: niente limiti di batteria, così il cerchio resta sempre disponibile
adb shell dumpsys deviceidle whitelist +it.voce.locale
```

Fatto: apri un campo di testo e il cerchio compare sopra la tastiera.

## Installazione diretta sul telefono

1. Scarica `Saywise-0.12.apk` sul telefono e aprilo. Se Android lo chiede, consenti al browser o al gestore file di installare app sconosciute.
2. Se Play Protect blocca l'installazione, tocca "Altri dettagli" → "Installa comunque". L'app non è sul Play Store, quindi l'avviso è normale.
3. Apri Saywise e tocca "Microfono" per concedere il permesso.
4. Tocca "Accessibilità" e attiva Saywise tra i servizi installati.
   - Se la voce è grigia ("Impostazione con restrizioni"): Impostazioni → App → Saywise → menu ⋮ in alto a destra → "Consenti impostazioni con restrizioni", poi riprova.
5. Copia il modello: collega il telefono al PC in modalità trasferimento file e metti `ggml-large-v3-turbo-q8_0.bin` in
   `Android/data/it.voce.locale/files/models/`
   (la cartella esiste dopo il primo avvio dell'app). Dal telefono stesso Android non lascia scrivere in `Android/data`, quindi per questo passaggio serve un PC, oppure il comando `adb push` qui sopra.
6. Riapri Saywise: nella schermata deve comparire la riga "Whisper large-v3-turbo-q8_0" con la spunta.

## Uso

Tocca il cerchio per iniziare, parla, toccalo di nuovo per inserire il testo. La trascrizione arriva qualche secondo dopo lo stop. Tieni premuto e trascina per spostare il cerchio.

Durante una telefonata Android può riservare il microfono alla chiamata: in quel caso l'app te lo segnala.

## Cerchio o tasto microfono della tastiera

Nella schermata dell'app puoi spegnere il cerchio flottante. Saywise è anche un metodo di immissione vocale: le tastiere che passano la dettatura al motore vocale di sistema (per esempio HeliBoard) lo aprono dal proprio tasto microfono. Attivalo in Impostazioni → Gestione generale → Elenco tastiere, oppure:

```bash
adb shell ime enable it.voce.locale/it.voce.VoiceIme
adb shell settings put secure default_voice_input_method it.voce.locale/it.voce.VoiceIme
```

La tastiera Samsung e Gboard usano solo il proprio motore vocale interno: con quelle resta il cerchio.

## Altri modelli

Va bene qualsiasi modello Whisper in formato ggml messo nella cartella `models`. L'app sceglie in quest'ordine: large-v3-turbo q8_0, q5_0, non quantizzato, large-v3 q5_0, medium q4_1, small, poi qualunque `.bin` presente. Su Snapdragon recenti q8_0 è più veloce di q5_0.

## Compilazione

Con JDK 17 e Android SDK (`ANDROID_HOME` impostato):

```bash
./gradlew assembleDebug
```

L'APK esce in `build/outputs/apk/debug/`. La libreria nativa `libvocewhisper.so` è già inclusa in `src/main/jniLibs/arm64-v8a`; per rigenerarla vedi [`native/README.md`](native/README.md).

## Crediti

Il flusso di dettatura riprende [Handy](https://github.com/cjpais/Handy) e la bolla di Wispr Flow; l'implementazione Android è indipendente. Riconoscimento: [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT) con i modelli Whisper di OpenAI (MIT); riserva: [Vosk](https://alphacephei.com/vosk/) (Apache 2.0). Dettagli in `src/main/assets/licenze`.
