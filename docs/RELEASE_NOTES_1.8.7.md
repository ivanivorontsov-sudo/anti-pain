# Clone Studio 1.8.7

Код этой версии написан ИИ (Grok Bot) по техническому заданию владельца репозитория. На живом Realme 15 5G (Android 16 / Realme UI 7.0) эта версия **не проверялась**: проверены только сборка, unit-тесты и Android Lint в CI. Все пункты ниже — исправления по коду и логам, а не подтверждённый результат на телефоне.

Package ID: `ru.ivanivorontsov.antipain.realme15.v187`, APK: `CloneStudio-v1.8.7-release.apk`.

## Яндекс Карты, Rostic's и долгий старт

- `IPermissionManager.checkPermission` на Android 15/16 вызывается как `(packageName, permissionName, persistentDeviceId, userId)`, а `checkUidPermission` — как `(uid, permissionName, deviceId)`. Прежний хук ждал старый порядок аргументов и пропускал проверку в систему, где виртуальный пакет неизвестен. Теперь оба порядка распознаются; normal-разрешения из `requestedPermissions` клона (`ACCESS_NETWORK_STATE`, `INTERNET`, `WAKE_LOCK` и т. д.) возвращают `PERMISSION_GRANTED`, необъявленные — `PERMISSION_DENIED`, dangerous-разрешения проверяются по реальному статусу Clone Studio в Android. Общей выдачи разрешений нет.
- `IActivityManager.checkPermission`, `checkPermissionForDevice` и `checkPermissionWithToken` обрабатываются одним хуком (раньше было два конфликтующих хука с одним именем); `IPackageManager.checkUidPermission` добавлен.
- Локальные кэши `PermissionManager` и `PackageManager` (`PropertyInvalidatedCache`) отключаются в каждом виртуальном процессе.
- `LoadedApk.makeApplication` вызывается напрямую: настоящая причина отказа больше не скрывается обёрткой рефлексии и пишется в logcat. Перед вызовом отключается кэш `PackageInfo`, из-за которого Android 16 мог не найти виртуальный пакет. Резервный путь по-прежнему использует classloader `LoadedApk` без повторного открытия DEX.
- `getCurrentUserId` всегда возвращает `int`; любой хук, вернувший `null` для примитивного типа, получает `0` / `false`.

## microG вместо системных Google Play services

- В контейнере появилась кнопка «Установить microG»: скачиваются официальные APK microG Services (`com.google.android.gms`) и microG Companion (`com.android.vending`) из последнего выпуска github.com/microg/GmsCore, SHA-256 сверяется с данными GitHub, файлы кешируются в приватной папке Clone Studio и ставятся в выбранное пространство вместо скопированных Google-компонентов.
- Кнопка «microG Settings» открывает настройки microG внутри контейнера (Self-Check, регистрация устройства, Cloud Messaging, вход в аккаунт).
- Подмена подписи работает только для виртуальных `com.google.android.gms` и `com.android.vending`, если они запрашивают `FAKE_PACKAGE_SIGNATURE` и содержат `meta-data fake-signature`: `signatures` и `signingInfo` заполняются этой подписью. Для этих пакетов `FAKE_PACKAGE_SIGNATURE` проверяется как выданное.
- `queryIntentServices` / `queryIntentActivities` показывают клонам пакеты, установленные внутри контейнера, раньше системных.
- После установки одного пакета кэш аккаунт-аутентификаторов больше не стирается целиком (ранее установка Companion удаляла аутентификатор `com.google` от GmsCore), `addAccountAsUser` больше не пустая заглушка.

## Suno

- Системный `ICredentialManager` перехватывается: если в пространстве стоит microG, запросы Credential Manager сразу получают `NoCredential`, чтобы приложение перешло на вход через Google Play services (microG); иначе запрос уходит от имени Clone Studio, а отказ системы возвращается как ошибка, а не зависание.
- Возврат из входа через браузер: Clone Studio принимает ссылки `clerk://…` и `com.suno.android://…` и передаёт их приложению внутри контейнера.
- Вызовы `audio` и `media_session` уходят в систему с пакетом и `AttributionSource` Clone Studio; IPC между виртуальными процессами не меняется.

## Что не сделано

- Ошибка `Parcel: Attempt to read or write from protected data` не исправлялась: нужен полный stack trace.
- Работа microG Self-Check, входа в Google-аккаунт, Яндекс Карт, Rostic's и звука в Suno на телефоне не подтверждена.
