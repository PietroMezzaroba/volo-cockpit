# Volo Cockpit

<a href="https://pietromezzaroba.github.io/volo-cockpit/"><img src="https://pietromezzaroba.github.io/volo-cockpit/img/copertina.png" alt="Volo Cockpit: 11.278 metri in crociera, su campo viola" width="100%"></a>

**[Pagina del progetto](https://pietromezzaroba.github.io/volo-cockpit/)** · **[Scarica l'APK](https://github.com/PietroMezzaroba/volo-cockpit/releases/latest)**

App Android per seguire il volo dal finestrino con i sensori del telefono: quota, velocità, fasi del volo, quota della cabina, cosa c'è sotto. Il motore è in Rust, l'interfaccia in Jetpack Compose. Nasce da [GPSTest Volo](https://github.com/PietroMezzaroba/gpstest), con codice e interfaccia nuovi.

## Le pagine
- **Volo**: quota, velocità, profilo del volo, fasi dal rullaggio all'atterraggio, quota della cabina dal barometro, paese e città sotto anche senza rete. Se il segnale manca, la posizione viene stimata per un po' e l'app lo dice. La quota è sul livello del mare da Android 14 in poi; sui telefoni più vecchi è quella grezza del GPS, che in Italia segna 40-50 m in più.
- **Cielo**: i satelliti visti dal finestrino, il segnale per banda L1 e L5, i controlli contro lo spoofing.
- **Traccia**: la linea del volo colorata per quota e il registro CSV, che può partire da solo al decollo.
- **Rete**: segnale 4G e 5G, celle vicine, distanza dall'antenna con il Timing Advance, punteggio contro le antenne false (IMSI catcher).
- **Movimento**: accelerazioni, turbolenza, spettro delle vibrazioni.

Il colore è sempre un dato: dall'arancio vicino a terra al viola in crociera, dal debole al forte nella rete. Il rosso è solo per le emergenze e la registrazione. In background la quota resta accanto all'orologio (Android 16 o successivo).

Non è uno strumento di navigazione: è per curiosità, non per la sicurezza del volo.

## Dati e rete
Tutto resta sul telefono, tranne due richieste quando c'è Internet: i riquadri della mappa a OpenStreetMap e gli identificativi della cella in uso a [BeaconDB](https://beacondb.net), per sapere dov'è l'antenna. Nessun account, pubblicità o statistica.

## Compilare
Servono JDK 17, SDK Android 37, NDK 27.2.12479018, Rust con i target `aarch64-linux-android` e `armv7-linux-androideabi`, e `cargo-ndk`. Il percorso dell'SDK va in `android/local.properties`.

    ./build-all.sh

Lo script prova il motore Rust, genera i collegamenti Kotlin (UniFFI), compila le librerie e l'APK. `tools/make_geo.py` ricostruisce `flight_geo.txt` dai dati Natural Earth e GeoNames.

## Licenza
Apache 2.0 (`LICENSE`). Mappa © OpenStreetMap; città [GeoNames](https://www.geonames.org) (CC BY 4.0); confini e mari Natural Earth (pubblico dominio); carattere Google Sans Flex, SIL Open Font License 1.1 (`licenses/`).
