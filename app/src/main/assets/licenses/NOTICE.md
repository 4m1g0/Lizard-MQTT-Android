# Licences

The code of this repository is under the MIT licence (`LICENSE`).

`app/src/main/assets/codec/codec.js`, and so the APK, also contains the [Kaitai Struct compiler](https://github.com/kaitai-io/kaitai_struct_compiler)
0.11 in its JavaScript build, which is under the **GNU General Public License, version 3 or later**
(`app/src/main/assets/licenses/GPL-3.0.txt`). MIT is compatible with it, but an APK as a whole must be distributed under the terms of the GPL. The
source code of the compiler is in the repository above, tag `0.11`; that of the rest of `codec.js` is in
[Lizard MQTT](https://github.com/4m1g0/Lizard-MQTT) (`src/codec`, `src/codec-mobile`), and that of the application is here.

The libraries inside `codec.js` and their licences are in `app/src/main/assets/licenses/third-party.txt`. The application also uses AndroidX, Jetpack
Compose, Kotlin, kotlinx, Netty and the HiveMQ MQTT Client (Apache License 2.0).
