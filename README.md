# SPIN / Vinyl Store — КР № 1–4

[Нейросети SPIN — данные, рекомендации и запуск](README_NEURAL_NETWORK.md) · [Как работает прогноз продаж](README_SALES_FORECAST.md)

## Веб-магазин SPIN из КР №3

Откройте Docker Desktop и выполните из корня проекта.

```bash
bash scripts/start-kr3.sh
```

В Windows запустите `.\scripts\start-kr3.ps1` в PowerShell.

Магазин открывается на [localhost:8080](http://localhost:8080/).
[Управление заказами](http://localhost:8080/admin.html) и [локальная почта](http://localhost:8025/) открываются отдельно.

Docker собирает React-интерфейс и включает его в Spring Boot JAR. При локальной
сборке JAR сначала соберите интерфейс с Node.js 22.12 или новее.

```bash
npm ci --prefix frontend
npm run build --prefix frontend
mvn -f backend/pom.xml clean package
```

## КР № 4 — Android-клиент

Клонируйте весь репозиторий и откройте каталог `android-client` в Android Studio.
Для сборки нужны Android SDK Platform 37.0, Node.js 22.12 или новее и npm в
`PATH`. Gradle собирает витрину из соседнего каталога `frontend` и включает её в
APK. Gradle использует JetBrains Runtime 21. Для запуска подойдёт эмулятор API 35.

Запустите backend указанной выше командой и проверьте
`http://localhost:8080/actuator/health`. После Gradle Sync запустите конфигурацию
`app`. Приложение откроет витрину. Войдите под учётной записью из backend.
Панель управления доступна сотрудникам в личном кабинете или по ярлыку
«Управление». Из неё кнопка «Открыть нативную панель» запускает Android-интерфейс
администрирования. При первом входе с временным паролем приложение предложит
его сменить. Для свежей базы данные администратора хранятся в локальном `.env`.

Из каталога `android-client` выполните команду.

```bash
./gradlew testDebugUnitTest assembleDebug
```

В Windows используется `.\gradlew.bat testDebugUnitTest assembleDebug`.
Готовый APK находится в `app/build/outputs/apk/debug/app-debug.apk`.

- Эмулятор обращается к `http://10.0.2.2:8080/api/`.
- Для физического устройства выполните `adb reverse tcp:8080 tcp:8080`
  и соберите с `-PVINYL_DEBUG_API_URL=http://127.0.0.1:8080/api/`.
- Для release передайте `-PVINYL_API_URL=https://ваш-сервер/api/` с реальным
  адресом backend. Без параметра используется зарезервированный адрес
  `https://example.invalid/api/`. Для установки release APK нужна подпись.

### Порядок показа на защите

1. Покажите health backend и откройте каталог в приложении. Войдите и проверьте
   восстановление сессии после перезапуска. В карточке альбома проверьте системное
   меню «Поделиться». Затем перейдите в панель управления и откройте нативную панель.
2. Откройте аналитику, заказы и справочник пластинок. В заказах проверьте поиск,
   пагинацию, обновление свайпом и умный фильтр, например `paid:yes price>=1000`.
3. Создайте и измените заказ, добавьте и закрепите заметку. Выберите несколько
   заказов, примените массовое действие, архивируйте и восстановите заказ.
   Архив можно найти запросом `archived:true`.
4. Проверьте предварительную проверку CSV, подтвердите импорт без ошибок
   и экспортируйте текущую выборку. Пример формата находится в `examples/orders.csv`.
5. Под администратором покажите создание и изменение пластинки, управление
   пользователями и поиск в аудите. Войдите под наблюдателем и покажите,
   какие действия доступны этой роли. Проверьте смену пароля и выход.
6. В коде откройте `VinylStoreApi`, `VinylSession` и `RefreshTokenStore`.
   Покажите добавление Bearer JWT и correlation ID, повтор запроса после refresh,
   хранение access JWT в памяти и шифрование refresh-токена ключом Android Keystore.

Ниже сохранена инструкция для консольного и настольного приложений КР №1–2.

---

# Vinyl Store Console

Консольная информационная система для учета заказов магазина виниловых пластинок.


- Maven-проект на Java 21.
- Подключение к PostgreSQL через JDBC.
- Слои `model`, `repository`, `service`, `db`.
- Интерфейс `CrudRepository`.
- CRUD для пользователей.
- CRUD для заказов.
- Поиск заказов по пластинке, исполнителю, общему тексту и ID.
- Фильтрация заказов по статусу и пользователю.
- Сортировка заказов по сумме и дате.
- Статистика больше чем по пяти показателям.
- Свои исключения для бизнес-ошибок и ненайденных сущностей.
- Экспорт заказов, пластинок и пользователей в `exports/orders.xlsx`.
- Docker Compose для запуска PostgreSQL.
- JavaFX-клиент для КР №2 с прямым JDBC-подключением к PostgreSQL.

```bash
docker compose up -d
```

В контейнере автоматически создается база `vinyl_store`, пользователь `postgres`, пароль `1234`, а SQL-скрипт `src/main/resources/database.sql` применяется при первом запуске контейнера.

## Запуск базы через Docker

```bash
docker compose up -d
```

Остановить базу:

```bash
docker compose down
```

Полностью удалить данные и создать базу заново:

```bash
docker compose down -v
docker compose up -d
```

## Запуск программы

```bash
mvn compile exec:java
```

Или запустите класс:

```text
ru.mirea.project.Main
```

## Запуск JavaFX-клиента

Перед запуском поднимите PostgreSQL:

```bash
docker compose up -d
```

Затем запустите настольное приложение:

```bash
mvn javafx:run
```

Главный класс JavaFX-приложения:

```text
ru.mirea.project.fx.VinylStoreFxApplication
```

В интерфейсе доступны обзор статистики, таблицы пользователей, заказов и каталога пластинок, CRUD-операции, поиск заказов, фильтры, сортировка и экспорт данных в Excel. При создании заказа пластинка выбирается из каталога, а сумма рассчитывается по цене и количеству. Телефоны пользователей проверяются и сохраняются в формате `+7XXXXXXXXXX`.
Ключевой интерфейс вынесен в FXML: `src/main/resources/ru/mirea/project/fx/main-view.fxml`.
Обработчики JavaFX находятся в `src/main/java/ru/mirea/project/fx/MainController.java`.

## Подключение

По умолчанию приложение подключается к:

```text
jdbc:postgresql://localhost:5432/vinyl_store
user: postgres
password: 1234
```

Эти параметры можно заменить переменными окружения:

```text
VINYL_DB_URL
VINYL_DB_USER
VINYL_DB_PASSWORD
```

Также параметры лежат в `src/main/resources/database.properties`:

```text
db.url=jdbc:postgresql://localhost:5432/vinyl_store
db.user=postgres
db.password=1234
```

Переменные окружения имеют приоритет над файлом настроек.

ER-описание находится в `docs/er-diagram.md`.
