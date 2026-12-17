# Уведомления о стороннем коде

## OpenClone

Код движка и интерфейса Клонатора основан на проекте [Nbill27/OpenClone](https://github.com/Nbill27/openclone).

Copyright (c) 2026 Nabil Deja. Лицензия MIT. Полный исходный текст лицензии находится в `THIRD_PARTY_LICENSES/OPENCLONE-MIT.txt`.

## REAndroid ARSCLib

Apache License 2.0. Используется для чтения и изменения бинарного AndroidManifest.xml и таблиц ресурсов.
Проект: https://github.com/REAndroid/ARSCLib

## Android apksig

Apache License 2.0. Используется для подписания APK.
Проект: https://android.googlesource.com/platform/tools/apksig/

## Bouncy Castle

Bouncy Castle License. Используется для генерации сертификатов и ключей.
Проект: https://www.bouncycastle.org/

## Shizuku API и Provider

MIT License. Используются для ограниченного доступа к системным командам Android через Shizuku User Service; root не требуется.
Проект: https://github.com/RikkaApps/Shizuku-API

## Тропа

Приложение Тропа собрано на открытых библиотеках. Их код в репозиторий не копируется, зависимости подключаются Gradle.

### AndroidX Media3 (ExoPlayer)

Apache License 2.0. Модули `media3-exoplayer`, `media3-session` и `media3-ui` 1.11.1 (`media3-common` подключается ими). Воспроизведение музыки и видео, очередь, фоновое воспроизведение через `MediaSessionService`, системное уведомление и управление с экрана блокировки, `PlayerView` для видео и миниатюры.
Проект: https://github.com/androidx/media

### AndroidX, Material 3, Activity, Lifecycle

Apache License 2.0. Интерфейс, корутины жизненного цикла и доступ к файлам через Storage Access Framework.
Проект: https://developer.android.com/jetpack

### Coil

Apache License 2.0. Превью изображений и обложек.
Проект: https://github.com/coil-kt/coil

### Android apksig

Apache License 2.0. Проверка подписи APK после копирования: перепакованный архив этой проверкой не проходит.
Проект: https://android.googlesource.com/platform/tools/apksig/

Корневой код репозитория Anti-Pain распространяется по GNU AGPL-3.0 (см. `LICENSE`). Каждый сторонний компонент сохраняет собственную лицензию.
