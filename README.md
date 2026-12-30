# Lizard MQTT for Android

Application to debug MQTT with text, binary, Protobuf and Kaitai Struct payloads. Phone version of [Lizard MQTT](https://github.com/4m1g0/Lizard-MQTT).

![Topics, a decoded message, its bytes and a chart](docs/img/screens.png)

## What it does

- Several connections at once: MQTT 3.1.1 and 5, TCP, TLS and WebSocket, client certificates, last will. If the phone does not know the certificate of a broker, you see its fingerprint and decide. They go on with the screen off.
- Topic tree, log with filters, and charts of any numeric field.
- Message inspector: fields linked to their bytes, difference with the previous message, history.
- Decoding rules by topic: Protobuf (with or without schema), Kaitai Struct, JSON, MessagePack, CBOR; steps before, and decoding of bytes fields inside.
- Publisher in text, JSON, hex, base64, MessagePack, CBOR, Protobuf or from a file; templates, repetition, and publish and wait for the answer.
- Opens and saves the session files of the desktop version, and imports its connections and those of MQTT Explorer.

English, Spanish and Japanese. Android 10 or later, with an up to date Android System WebView: without it messages arrive but are not decoded.

![Publish and wait for the answer, a decoding rule, the difference with the message before, and the log](docs/img/more.png)

## Status

Tested on a Xiaomi 13T Pro (Android 16) with a broker on a PC: the codec, TLS, WebSocket, the stored passwords and all the screens of the pictures.
Not tested: client certificates, other phones, and hours of connection on battery.

## Build

Needs JDK 21, and the Android SDK with `platforms;android-37.2` and `build-tools;37.0.0`; `local.properties` with `sdk.dir=<path of the SDK>`.

```sh
./gradlew :app:assembleRelease       # signed with the key of tools/make-key.sh, or with the debug key if there is none
./gradlew :app:testDebugUnitTest     # needs node and mosquitto; it starts its own brokers on 127.0.0.1
./gradlew :app:connectedDebugAndroidTest   # on a phone: see demo/README.md
```

`app/src/main/assets/codec/codec.js` is built in the desktop repository with `npm run build:mobile`.

## Licence

MIT; the APK also contains the Kaitai Struct compiler, which is GPL: see [NOTICE.md](NOTICE.md).
