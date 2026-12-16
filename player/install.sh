#!/usr/bin/env bash
# Instala la APK de depuración en el dispositivo F20 Pro conectado por adb.
# Uso: ./install.sh [serial]   (serial opcional si hay varios dispositivos)
set -euo pipefail
ADB=/root/dev/android-sdk/platform-tools/adb
APK="$(cd "$(dirname "$0")" && pwd)/app/build/outputs/apk/debug/app-debug.apk"

echo "== Dispositivos =="
"$ADB" devices -l

if [ $# -ge 1 ]; then ADB_ARGS=(-s "$1"); else ADB_ARGS=(); fi

echo "== Instalando $APK =="
"$ADB" "${ADB_ARGS[@]}" install -r "$APK"

echo "== Lanzando app =="
"$ADB" "${ADB_ARGS[@]}" shell am start -n com.f20pro_mp.player/.MainActivity
echo "Listo."