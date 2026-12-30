# Lizard MQTT for Android

Kotlin and Compose. Phone version of [Lizard MQTT](https://github.com/4m1g0/Lizard-MQTT), which is the reference of behaviour.

- `Hub.kt`: all that the screens can see and ask. `core/` implements it (MQTT with HiveMQ, storage, service); `FakeHub` in the tests invents data.
- `codec/` + `assets/codec/`: the codec of the desktop version (TypeScript), built there with `npm run build:mobile` and run in `androidx.javascriptengine`. Do not edit the asset.
- `ui/`: one file per screen, one string file per area, in English, Spanish and Japanese.
- `demo/`: invented devices for the tests on a phone, and the pictures of the README and the shop. The codec runs in `node` on the PC and in the WebView on a
  phone, which fail in different ways: try changes of `codec/` on both.
- The tests of screens run on the PC (Robolectric) and leave pictures in `app/build/pictures`.

Tests only use brokers on 127.0.0.1. Code and comments in English.
