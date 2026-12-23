# Anti-Pain — коллекция полезных программ

**Anti-Pain** — название этого GitHub-репозитория и коллекции самостоятельных программ, утилит и экспериментов.

У каждого приложения внутри коллекции собственное название, значок, версия и установочный файл. **Anti-Pain не является названием Android-приложения-клонатора.**

## Проекты

### Folder Audit

Офлайн-утилита для создания и проверки SHA-256 снимков папок. Позволяет обнаружить новые, изменённые и пропавшие файлы в резервной копии. В версии 1.1.0 добавлен графический интерфейс на Tkinter, усилена проверка структуры манифеста и подготовлен переносимый ZIP-пакет. В версии 1.2.0 добавлен экспорт подробного отчёта в CSV из GUI и CLI с защитой от формульной интерпретации имён файлов.

- Исходный код: [tools/folder-audit](tools/folder-audit/)
- Релизы и переносимый пакет: [Folder Audit Releases](https://github.com/ivanivorontsov-sudo/anti-pain/releases)
- Требуется Python 3.10+; сторонние пакеты и сетевое соединение не нужны.

### Clone Studio

Приложение для создания отдельных пространств приложений и самостоятельных APK-копий на Android.

- Текущая ветка разработки: [release/v1.8.4](https://github.com/ivanivorontsov-sudo/anti-pain/tree/release/v1.8.4)
- README приложения: [Clone Studio — описание, ограничения и журнал изменений](https://github.com/ivanivorontsov-sudo/anti-pain/blob/release/v1.8.4/README.md)
- Релизы: [страница выпусков Anti-Pain](https://github.com/ivanivorontsov-sudo/anti-pain/releases)
- Последняя сборка: [Clone Studio v1.8.4 — APK](https://github.com/ivanivorontsov-sudo/anti-pain/releases/download/v1.8.4/CloneStudio-1.8.4-release.apk)

**Статус совместимости:** в журналах v1.8.3 подтверждён вылет Suno при инициализации Firebase: резервный объект `Application` не регистрировался в `LoadedApk.mApplication`, и Android 16 возвращал пустой `getApplicationContext()`. В v1.8.4 это исправлено: объект приложения записывается и проверяется до установки виртуальных ContentProvider. Также удалён прежний фильтр Firebase Analytics registrar, который не устранял первопричину.

v1.8.4 прошла unit-тесты, Android Lint и сборку APK в GitHub Actions. **Это подтверждает сборку, но не гарантирует работу Suno, Google Play или GitHub на каждом устройстве.** В журналах v1.8.3 отдельно остаются ошибки фоновых ContentProvider Play Маркета; журнала процесса GitHub (`com.github.android`) пока нет. Эти приложения требуют повторной проверки на Realme 15 5G / Android 16.

Для v1.8.4 используется отдельный идентификатор приложения `ru.ivanivorontsov.antipain.realme15.v184`, поэтому она устанавливается отдельно от v1.8.3. Автоматический перенос виртуальных пространств между версиями не гарантируется. Если релиз подписан временным ключом CI, следующее обновление может потребовать отдельной установки; для совместимых обновлений нужно настроить постоянный ключ подписи в GitHub Actions Secrets.

### Во весь лист

Печать фотографии на весь лист Epson L3260 в Windows: по Wi‑Fi и по USB, без белой рамки на форматах, где принтер это умеет.

- Папка: [fullsheet](fullsheet/)
- Установщик Windows: [VoVesList-Setup-1.0.1.exe](https://github.com/ivanivorontsov-sudo/anti-pain/releases/download/fullsheet-1.0.1/VoVesList-Setup-1.0.1.exe)
- Как запустить: [fullsheet/README.md](fullsheet/README.md)

## Принцип коллекции

Репозиторий может содержать несколько независимых приложений. Название Anti-Pain обозначает только общий каталог и не подменяет брендинг отдельных программ.
