# Уведомления о стороннем коде

## OpenClone — APK-клонирование

Часть интерфейса и APK-режима основана на [Nbill27/OpenClone](https://github.com/Nbill27/openclone).

Copyright (c) 2026 Nabil Deja. Лицензия MIT. Полный текст сохранён в `THIRD_PARTY_LICENSES/OPENCLONE-MIT.txt`.

## BlackBox / NewBlackbox / MaxCloner — виртуальный Android-движок

Anti-Pain 1.2.0 включает движок виртуализации MaxCloner в виде закреплённого Git submodule: `vendor/MaxCloner`.

- MaxCloner: https://github.com/ashiquesheriefofficial-max/MaxCloner
- Основа NewBlackbox: https://github.com/ALEX5402/NewBlackbox
- Исходная реализация BlackBox: проект BlackBox virtual engine
- Лицензия: Apache License 2.0.
- Copyright и attribution: см. `vendor/MaxCloner/NOTICE` и `vendor/MaxCloner/LICENSE`.

В соответствии с Apache-2.0 сохраняются исходные лицензия и уведомления. Изменения приложения Anti-Pain выполняются в отдельном корневом коде; workflow также добавляет путь пакета Anti-Pain в список host-путей нативного движка при сборке.

В форке MaxCloner автоматическая отправка log-файлов отключена: `ClientConfiguration.getLogSenderChatId()` возвращает `null`. Anti-Pain не задаёт Telegram chat ID для отправки логов.

## REAndroid ARSCLib

Apache License 2.0. Используется в APK-режиме для чтения и редактирования бинарного AndroidManifest.xml и таблиц ресурсов.

Проект: https://github.com/REAndroid/ARSCLib

## Android apksig

Apache License 2.0. Библиотека AOSP используется для подписания APK-копий.

Проект: https://android.googlesource.com/platform/tools/apksig/

## Bouncy Castle

Bouncy Castle License. Используется в APK-режиме для генерации сертификатов и ключей.

Проект: https://www.bouncycastle.org/

## AndroidX и Material Components

Используются AndroidX Core, AppCompat, RecyclerView, Lifecycle, Kotlin Coroutines и Google Material Components. Условия распространения — лицензии соответствующих проектов (Apache-2.0).

## Корневой проект

Лицензия кода Anti-Pain указана в корневом файле `LICENSE`. Каждая сторонняя библиотека и вложенный виртуальный движок сохраняют собственную лицензию.


## Локальные исправления виртуального движка в Anti-Pain 1.5.0

GitHub Actions применяет проверенные локальные изменения к закреплённому подмодулю MaxCloner скриптом `.github/scripts/patch_blackbox_engine.py`. Исправления отключают экспериментальное подавление исключений и фиктивные ответы авторизации, оставляют GMS Binder-прокси прозрачным и исправляют импорт split APK/native-библиотек предустановленных пакетов. Исходный подмодуль, его LICENSE и NOTICE сохраняются; сторонний GPL-код в движок не переносится.
