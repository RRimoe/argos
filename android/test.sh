#!/usr/bin/env bash
# Installa l'app e la prova su un telefono collegato o simulato.
set -uo pipefail
cd "$(dirname "$0")"
app=io.github.rrimoe.argos
adb install -r app/build/outputs/apk/release/app-release.apk
adb install -r -t app/build/outputs/apk/androidTest/release/app-release-androidTest.apk
# Un servizio vocale finto, per provare la dettatura.
adb shell pm grant $app.test android.permission.RECORD_AUDIO
adb shell settings put secure voice_recognition_service $app.test/argos.FakeVoice
adb emu geo fix 9.19 45.46 >/dev/null
adb shell dumpsys package com.google.android.webview | grep -m1 versionName
adb logcat -c
adb shell am instrument -w -r "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee instrument.txt
mkdir -p out
adb pull "/sdcard/Android/data/$app/files/." out/ || true
adb logcat -d | grep -E 'System.out|AndroidRuntime|chromium|argos' | tail -150
grep -q '^OK (1 test)' instrument.txt
