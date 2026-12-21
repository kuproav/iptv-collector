# Обновления через GitHub — пошагово

Схема: исходники лежат в **публичном** репозитории GitHub, при появлении тега
`vX.Y.Z` GitHub Actions собирает подписанный APK и публикует его в Releases.
Приставки раз в 12 часов смотрят последний релиз и обновляются сами.

Почему публичный: приложение читает `api.github.com` без авторизации. Приватный
репозиторий потребовал бы вшить в APK токен — его можно вытащить из приложения,
поэтому так не делаем. Ключ подписи в репозиторий **не попадает**, он лежит в
Secrets GitHub.

## Что нужно один раз

### Шаг 1. Поставить GitHub CLI (5 минут)

В PowerShell:

```powershell
winget install --id GitHub.cli
```

Закрыть и открыть PowerShell заново, проверить:

```powershell
gh --version
```

### Шаг 2. Войти в свой аккаунт

```powershell
gh auth login
```

Отвечать так:

- `GitHub.com`
- `HTTPS`
- `Login with a web browser`
- скопировать код, нажать Enter, вставить код в браузере, подтвердить

Проверка:

```powershell
gh auth status
```

Должно быть `Logged in to github.com as <ваш логин>`.

### Шаг 3. Создать репозиторий и залить код

Выполнить в папке проекта:

```powershell
cd 'H:\Finished Video\platform-tools\IPTV-Collector'
gh repo create iptv-collector --public --source=. --remote=origin --push
```

Команда создаст `https://github.com/<логин>/iptv-collector` и зальёт туда код.

### Шаг 4. Положить ключ подписи в Secrets

Ключ подписи уже есть локально: `keystore\iptv-collector.jks`. В репозиторий он
не попадает (стоит в `.gitignore`), но CI без него не соберёт обновляемый APK.

```powershell
$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes('keystore\iptv-collector.jks'))
$b64 | gh secret set KEYSTORE_BASE64
'iptvcollector' | gh secret set KEYSTORE_PASSWORD
```

Проверка:

```powershell
gh secret list
```

Должны быть два секрета: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`.

### Шаг 5. Выпустить первый релиз

```powershell
git tag v0.8.2
git push origin v0.8.2
```

Дальше автоматически:

1. GitHub Actions собирает APK (~3–5 минут);
2. создаётся релиз `v0.8.2` с файлом `IPTV-Collector-0.8.2.apk`.

Смотреть прогресс:

```powershell
gh run watch
```

или открыть `https://github.com/<логин>/iptv-collector/actions`.

Проверить, что релиз появился:

```powershell
gh release list
```

## Установка на приставки

Первую версию ставят вручную, дальше обновления приходят сами (версии до
0.5.5 обновляться не умеют — их нужно один раз заменить вручную).

```powershell
adb connect <адрес приставки>:5555
adb install -r IPTV-Collector-0.8.2.apk
```

Скачать APK из релиза:

```powershell
gh release download v0.8.2 --pattern '*.apk'
```

На приставке без root один раз разрешить установку из коллектора — иначе
система не даст принять скачанный APK:

```powershell
adb shell appops set com.iptvcollector REQUEST_INSTALL_PACKAGES allow
```

На TX5 это не нужно: там установка идёт через `su` и разрешений не спрашивает.

### Как обновление выглядит на приставке

| Приставка | Что происходит |
|---|---|
| TX5 (есть root) | APK скачивается и ставится **молча** через `su pm install`; служба перезапускается сама |
| Mi Box / любой без root | приходит уведомление «Обновление скачено — нажмите, чтобы установить»; одно нажатие пультом, потом «Установить» |

Проверка вручную: на экране коллектора кнопка **«Обновление ПО»**.
Результат пишется строкой под кнопками.

## Как выпускать следующую версию

1. Поменять в `app/build.gradle`:

   ```groovy
   versionCode 45
   versionName "0.8.4"
   ```

   `versionCode` обязан вырасти, иначе Android не примет обновление.

2. Дописать запись о версии в начало `CHANGELOG.md`.

3. Закоммитить и поставить тег:

   ```powershell
   git add -A
   git commit -m "0.8.4: ..."
   git tag v0.8.4
   git push origin main --tags
   ```

4. Приставки увидят новую версию при следующей проверке (раз в 12 часов).
   CI иногда падает на `429 Too Many Requests` от Maven Central — перезапуск:
   `gh run rerun <id> --failed`.

Тег обязан начинаться с `v` и совпадать с `versionName` — по нему считается
«новее или нет».

## Если что-то пошло не так

| Симптом | Причина |
|---|---|
| Actions падает на `Restore signing key` | не задан секрет `KEYSTORE_BASE64` |
| Actions падает на `./gradlew` | нет прав на запуск — в workflow стоит `chmod +x gradlew`; проверить, что файл залит в репозиторий |
| В приложении «нет ответа от GitHub» | нет интернета, или репозиторий приватный, или релиз ещё черновик |
| «в последнем релизе нет APK» | в релизе нет файла `*.apk` — сборка не дошла до шага публикации |
| Уведомление есть, установка не начинается | не разрешена установка из этого источника: Настройки → Приложения → IPTV Collector → «Установка неизвестных приложений» |

## Безопасность

- APK принимается только с **той же подписью**, что у установленного
  приложения. Подменить файл в релизе и подсунуть чужой APK не получится.
- В репозиторий не попадают: ключ подписи, `local.properties`, собранные APK.
- Пароль ключа лежит в секрете CI, в коде остаётся только значение по умолчанию
  для локальных сборок.
