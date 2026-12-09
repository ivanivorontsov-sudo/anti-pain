# Clone Studio 1.8.8

Код этой версии написан ИИ (Grok Bot) по логу тестирования v1.8.7 на Realme 15 5G (Android 16 / Realme UI 7.0). На живом телефоне эта версия **не проверялась**: проверены только сборка, unit-тесты и Android Lint в CI. Всё ниже — исправления по коду и logcat, а не подтверждённый результат.

Package ID: `ru.ivanivorontsov.antipain.realme15.v188`, APK: `CloneStudio-v1.8.8-release.apk`.

## Что показал лог v1.8.7

- **Suno: не играют музыка и видео.** При нажатии «играть» поток `ExoPlayer:Playback` падал с `SecurityException: Calling uid: 10386 doesn't match source uid: 10002` в `IWifiManager.acquireWifiLock`. ExoPlayer берёт WifiLock при потоковом воспроизведении независимо от типа сети, поэтому падение происходит и на мобильных данных. Причина: в `Bundle extras` вызова лежал `AttributionSource` с виртуальным uid 10002, а система ждёт uid Clone Studio.
- **Яндекс Карты: падение через некоторое время.** `SecurityException: Permission Denial: registerScreenCaptureObserver … requires android.permission.DETECT_SCREEN_CAPTURE`: у Clone Studio нет этого разрешения, а вызов уходил в `ActivityTaskManager` как есть.
- **Оба приложения:** `LoadedApk.makeApplication` падал с `NullPointerException` в `registerAppInfoToArt`, потому что у виртуального `ApplicationInfo` были `splitSourceDirs`, но не было `splitNames`. Из-за этого основной путь запуска `Application` отключался и использовался резервный.
- **JobScheduler:** на Android 14+ первый аргумент `schedule`/`enqueue`/`cancel` — строка namespace (обычно `null`), а не `JobInfo`. Хук считал это пустым аргументом и отвечал отказом, поэтому фоновые задачи (WorkManager, Datadog и др.) не ставились: в логе 61 такая запись.

## Что изменено

- `IWifiManager`: все вызовы идут в систему с пакетом, `AttributionSource` (в том числе внутри `Bundle`) и `WorkSource` Clone Studio. `acquireWifiLock`, `updateWifiLockWorkSource` и `releaseWifiLock` дополнительно защищены: если система всё равно отказывает с `SecurityException`, вызов становится безопасной пустышкой (`true` / ничего), и воспроизведение продолжается без WifiLock. От типа сети (Wi-Fi или мобильные данные) это не зависит.
- `IActivityTaskManager.registerScreenCaptureObserver` и `unregisterScreenCaptureObserver`: если у Clone Studio нет `DETECT_SCREEN_CAPTURE`, вызов не уходит в систему и ничего не делает; если разрешение есть, вызов выполняется, а отказ системы подавляется. Разрешение приложению не выдаётся.
- `IConnectivityManager` и `ITelephonyManager`: пакет, `AttributionSource` и `WorkSource` виртуального приложения заменяются на данные Clone Studio, чтобы вызовы сети и мобильной связи не отклонялись из-за виртуального uid. Подмена касается только вызовов в системные сервисы; IPC между виртуальными процессами не менялся.
- `PowerManager.acquireWakeLock` уже был безопасной пустышкой и не менялся.
- `ApplicationInfo.splitNames` теперь заполняется по именам установленных split-APK, при запуске процесса это проверяется ещё раз.
- `JobScheduler`: хуки `schedule`, `enqueue` и `cancel` находят `JobInfo` и идентификатор задачи по типу аргумента, а не по позиции 0.
- Сохранены исправления v1.8.5–v1.8.7: ранняя инициализация hiddenapibypass, разделение `AttributionSource`, строгая фильтрация `ContentProvider`, виртуальная маршрутизация `IAccountManager`.

## Что не сделано

- Проверка лицензии Google Play (pairip) в Suno по-прежнему не проходит: `Not allowed to bind with the licensing service: com.android.vending.licensing.IBackgroundLicensingService`. Это защита приложения от модификации, она не исправлялась; покупки и подписки в Suno из-за этого недоступны («Billing service unavailable»).
- Воспроизведение музыки и видео в Suno, загрузка таймингов песен и работа Яндекс Карт на телефоне не подтверждены.
- Ошибка `Parcel: Attempt to read or write from protected data` не исправлялась: нужен полный stack trace.
