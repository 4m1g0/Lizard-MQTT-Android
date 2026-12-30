# Tests on a phone and pictures

`sim.mjs` starts mosquitto on 127.0.0.1 and invents two greenhouses and a house. It takes its libraries from the
[desktop version](https://github.com/4m1g0/Lizard-MQTT), and the schemas from `app/src/androidTest/assets`.

```sh
node demo/sim.mjs <desktop repository>
for p in 18935 18936 18937 18938 18939; do adb reverse tcp:$p tcp:$p; done
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w org.lizardapps.mqtt.test/androidx.test.runner.AndroidJUnitRunner     # all; TourTest takes two minutes
```

Without the simulator only the tests of the codec run. They work in folders of their own: what the application had is not touched. Gradle's
`connectedDebugAndroidTest` also works, but it uninstalls the application at the end.

`TourTest` leaves its pictures in `cache/pictures` of the application (`adb exec-out run-as org.lizardapps.mqtt cat cache/pictures/fields.png`), in the
language given with `adb shell cmd locale set-app-locales org.lizardapps.mqtt --user 0 --locales es`. With those of the two languages in `<folder>/en` and
`<folder>/es`, `node demo/store.mjs <desktop repository> <folder>` makes `docs/store` (1080 × 1920) and `docs/img`.
