#!/bin/bash
# Запуск локального стенда с одним уже запущенным Android-эмулятором.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
adb="$ANDROID_HOME/platform-tools/adb"
if [[ ! -f .env ]]; then
  echo 'Создайте .env по инструкции DEPLOY.md.' >&2
  exit 1
fi
if ! "$adb" -e get-state >/dev/null || [[ "$("$adb" -e shell getprop sys.boot_completed | tr -d '\r')" != 1 ]]; then
  echo 'Запустите один эмулятор в Device Manager и дождитесь загрузки.' >&2
  exit 1
fi
docker compose up --build -d
for attempt in {1..60}; do
  if curl --max-time 2 -fs http://localhost:8000/health >/dev/null; then
    (cd android && ./gradlew assembleDebug)
    "$adb" -e install -r android/app/build/outputs/apk/debug/app-debug.apk
    "$adb" -e shell am start -n ru.homepharmacy/.MainActivity
    exit 0
  fi
  sleep 1
done
docker compose logs --tail=30 api db
exit 1
