# Платформа конвертации XML → JSON

Два сервиса Spring Boot на Java 21 обмениваются JSON-событиями через RabbitMQ. Веб-интерфейс обслуживает API gateway.

## 1. Запуск

В корне проекта выполните:

```sh
docker compose up --build
```

Дождитесь запуска обоих приложений. UI доступен на [localhost:8080](http://localhost:8080/), RabbitMQ Management — на [localhost:15672](http://localhost:15672/) (логин и пароль `admin`).

## 2. Сценарий через curl

Примеры команд рассчитаны на Bash. Отправьте XML:

```sh
curl -i -X POST http://localhost:8080/api/v1/conversions \
  -H 'Content-Type: application/json' \
  -d '{"xml":"<note><to>Alice</to><body>Hi</body></note>"}'
```

API после фиксации заявки и события в H2 возвращает `202 Accepted` и заголовок `Location: /api/v1/conversions/<id>`. Пример тела:

```json
{"id":"0b39b07f-64b5-4cdb-9063-6f03c9e719c1","status":"PENDING"}
```

Подставьте полученный UUID и сразу проверьте статус:

```sh
ID=0b39b07f-64b5-4cdb-9063-6f03c9e719c1
curl "http://localhost:8080/api/v1/conversions/$ID"
```

```json
{"id":"0b39b07f-64b5-4cdb-9063-6f03c9e719c1","status":"PENDING","submittedAt":"2026-11-25T12:00:00Z","completedAt":null,"jsonResult":null}
```

Подождите около трёх секунд и повторите запрос:

```sh
sleep 3
curl "http://localhost:8080/api/v1/conversions/$ID"
```

```json
{"id":"0b39b07f-64b5-4cdb-9063-6f03c9e719c1","status":"COMPLETED","submittedAt":"2026-11-25T12:00:00Z","completedAt":"2026-11-25T12:00:02.500Z","jsonResult":"{\"to\":\"Alice\",\"body\":\"Hi\"}"}
```

Запросите сам результат:

```sh
curl -i "http://localhost:8080/api/v1/conversions/$ID/result"
```

Ответ `200 OK` с `Content-Type: application/json`:

```json
{"to":"Alice","body":"Hi"}
```

Для неизвестного UUID оба GET возвращают `404`. Запрос результата до завершения возвращает `409`. Пустой, некорректный XML, XML с DOCTYPE и XML больше 1 МиБ в UTF-8 возвращают `400`.

## 3. Сценарий через UI

Откройте [localhost:8080](http://localhost:8080/), вставьте XML или нажмите **Load example**, затем **Convert**. В таблице появится запись со статусом **PENDING**. Страница опрашивает статусы раз в секунду, пока есть незавершённые заявки. Примерно через три секунды появится **COMPLETED**. Нажмите **View JSON**, чтобы открыть отформатированный результат. История хранится в памяти открытой страницы.

## 4. Где смотреть очереди

В [RabbitMQ Management](http://localhost:15672/) откройте **Queues and Streams**. Там видны durable-очереди `xml.conversion.requests` и `json.conversion.results`. На вкладке **Connections** видны два подключения, по одному на сервис.

Контракты обмена проходят через direct exchange `converter.exchange`. Поля `id` передаются как UUID, даты — как строки ISO 8601, полезная нагрузка — как строки.

| Очередь | Routing key | Событие |
| --- | --- | --- |
| `xml.conversion.requests` | `conversion.requested` | `ConversionSubmitted(id, xmlPayload, submittedAt)` |
| `json.conversion.results` | `conversion.completed` | `ConversionCompleted(id, jsonResult, completedAt)` |

## 5. Почему POST отвечает 202

Gateway валидирует XML и возвращает `202` после коммита заявки и события. Релей публикует запрос асинхронно. Если RabbitMQ временно недоступен, заявка остаётся в `PENDING`. При ошибке доступа к БД API возвращает `503`.

## 6. Гарантия доставки

RabbitMQ доставляет запросы worker'у по модели **at-least-once**. Worker отправляет `basicAck` только после того, как RabbitMQ подтвердил публикацию и маршрутизацию `ConversionCompleted`. Если worker упадёт до `basicAck`, брокер вернёт запрос в `xml.conversion.requests`. При исключении обработки worker отправляет `basicNack` с `requeue=true`. Статусы и результаты сохраняются в файловой H2.

## 7. Защита от дублей

Gateway атомарно проверяет и обновляет состояние в репозитории. Если заявка уже в `COMPLETED`, он игнорирует повторный результат и пишет WARN. Worker детерминированно преобразует один и тот же XML в тот же JSON при повторной доставке.

## 8. Проверка повторной доставки после остановки worker

Откройте очередь `xml.conversion.requests` в RabbitMQ Management. Чтобы было достаточно времени увидеть счётчики и остановить worker, временно увеличьте `converter.processing-delay-ms` в конфиге worker, например до `15000`, и пересоберите его командой `docker compose up -d --build xml-to-json-converter`.

Отправьте новую конверсию и запомните UUID. Пока worker ждёт, счётчик **Unacked** увеличится. В другом терминале выполните:

```sh
docker compose kill xml-to-json-converter
```

После закрытия соединения **Unacked** уменьшится, а сообщение перейдёт в **Ready**. Запустите worker снова:

```sh
docker compose up xml-to-json-converter
```

В логах появится `received conversion <id> (redelivered=true)` с тем же UUID. После завершения GET вернёт `COMPLETED`. Верните задержку `2500` и пересоберите worker после эксперимента.

## 9. Структура проекта

```text
.
├── docker-compose.yml
├── README.md
├── conversion-api-gateway/
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/example/converter/gateway/
│       │   ├── api/             REST, DTO ответов и обработка ошибок
│       │   ├── application/     Приём, чтение статуса и применение результата
│       │   ├── domain/          Заявка, статусы, события и порты
│       │   └── infrastructure/  JDBC, outbox, DOM-валидатор, RabbitMQ
│       └── resources/
│           ├── application.yml
│           └── static/          index.html, app.js, styles.css
└── xml-to-json-converter/
    ├── Dockerfile
    ├── pom.xml
    └── src/main/
        ├── java/com/example/converter/worker/
        │   ├── api/             Входной DTO очереди
        │   ├── application/     Обработка заявки и отправка результата
        │   ├── domain/          Событие результата и порты
        │   └── infrastructure/  Jackson-конвертер и адаптеры RabbitMQ
        └── resources/
            └── application.yml
```

## Сага, outbox, идемпотентность

**Сценарий** — клиент сдаёт XML и получает доступ к готовому JSON по UUID заявки. В коде работают приём заявки через outbox, конвертация и идемпотентная запись результата. Сага ниже показывает, как расширить этот процесс для отмены и отзыва результата. Хранилище worker, дополнительные события, статусы и компенсации существуют только в проекте саги.

### Шаги саги

| Шаг | Локальная транзакция | Событие-факт | Компенсация | Видимое промежуточное состояние |
| --- | --- | --- | --- | --- |
| 1. Принять XML | Gateway создаёт заявку и строку outbox в одной транзакции | `ConversionSubmitted` | Закрыть заявку как `FAILED` или `CANCELLED`, сохранить UUID для защиты от поздних ответов | Клиент видит `PENDING`, результат недоступен |
| 2. Занять слот обработки | Worker создаёт задание с уникальным UUID заявки и резервирует слот | `ConversionStarted` | Освободить слот, закрыть задание | Worker видит `PROCESSING`, gateway после получения события показывает этот статус клиенту |
| 3. Подготовить JSON | Worker после вычисления сохраняет временный JSON и освобождает слот | `ConversionCompleted` | Удалить временный JSON и отметить задание отменённым | У worker `RESULT_READY`, у клиента ещё `PROCESSING` |
| 4. Открыть результат | Gateway сохраняет JSON и разрешает чтение через GET | `ResultAvailable` | При отзыве закрыть доступ, очистить JSON, зафиксировать `REVOKED` | Клиент видит `COMPLETED` и получает JSON |

Каждый участник записывает исходящий факт в свой outbox в той же локальной транзакции, что и изменение данных. При окончательной ошибке конвертации worker фиксирует `ConversionFailed` и освобождает слот, затем gateway закрывает заявку. При отмене компенсируем завершённые шаги в обратном порядке. Освобождение уже свободного слота ничего не меняет. Отзыв запрещает дальнейшее чтение, но вернуть уже скачанный JSON невозможно.

### Хореография

Участвуют два сервиса — gateway и worker. Основной путь линейный, а ветви ошибки и отмены затрагивают только владельцев заявки и временного результата. Каждый сервис может принять решение по факту из своей очереди, поэтому отдельный координатор не нужен. Если добавятся оплата, квоты и зависимые таймауты, порядок компенсаций будет проще контролировать в оркестраторе.

```mermaid
flowchart TD
    C[Клиент] -->|POST XML| G
    subgraph TX["Gateway · одна транзакция H2"]
        G["INSERT conversions · PENDING"] --> O["INSERT outbox · ConversionSubmitted"]
        O --> K[COMMIT]
    end
    K -->|202 и UUID| C
    K --> R[Релей читает неопубликованные события]
    R -->|publish| Q[(RabbitMQ)]
    Q -->|confirm без возврата| M[Релей ставит published_at]
    Q -->|ConversionSubmitted| W[Worker · PROCESSING]
    W -->|ConversionStarted через RabbitMQ| P[Gateway · PROCESSING]
    W -->|Успех| J[Worker · RESULT_READY]
    J -->|ConversionCompleted через RabbitMQ| D[Gateway · COMPLETED]
    D -->|ResultAvailable| T[Worker удаляет временный JSON]
    W -->|Ошибка, слот освобождён| F[ConversionFailed]
    F -->|RabbitMQ| E[Gateway · FAILED]
    P -->|Отмена| X[Gateway · CANCELLED]
    D -->|Отзыв, доступ закрыт| Y[Gateway · REVOKED]
    X -->|ConversionCancelled через RabbitMQ| Z[Worker освобождает слот и удаляет JSON]
    Y -->|ResultRevoked через RabbitMQ| Z
```

В проекте саги gateway принимает завершение из `PENDING` или `PROCESSING`, поскольку события могут прийти в другом порядке. Поздний старт не меняет конечный статус. Worker сохраняет отметку об отмене даже до получения заявки, чтобы запоздавший запрос не создал задание заново.

### Transactional outbox в gateway

В [версии ДЗ-10](https://github.com/denissotnikov4/APIFirstSberQueue/blob/277e82e0cfb7e88789e1a0da9ac8bf5c3baca359/conversion-api-gateway/src/main/java/com/example/converter/gateway/application/SubmitConversionUseCase.java) метод `submit` вызывал `repository.save(request)`, затем `publisher.publish(...)`. При падении между вызовами сообщение не уходило, а память процесса терялась. При потере подтверждения брокер мог уже принять сообщение, хотя gateway помечал заявку как ошибочную.

Теперь [saveWithOutbox](conversion-api-gateway/src/main/java/com/example/converter/gateway/infrastructure/JdbcConversionRepository.java) под `@Transactional` вставляет заявку и событие в одну H2. Ошибка любой вставки откатывает обе. [Схема SQL](conversion-api-gateway/src/main/resources/schema.sql) отделяет идентификатор события от UUID заявки.

| Поле outbox | Содержание |
| --- | --- |
| `id` | UUID, первичный ключ строки события |
| `event_type` | Тип события, сейчас `ConversionSubmitted` |
| `payload` | CLOB с JSON сообщения, включая UUID заявки, XML и время приёма |
| `created_at` | Время создания с часовым поясом |
| `published_at` | Время подтверждённой публикации, до неё NULL |

[Релей](conversion-api-gateway/src/main/java/com/example/converter/gateway/infrastructure/OutboxRelay.java) через 500 мс после завершения предыдущего опроса выбирает до 16 неопубликованных заявок по `created_at, id`. Он отправляет каждую в `converter.exchange` с ключом `conversion.requested`. Только после положительного publisher confirm без возврата сообщения релей отдельным UPDATE выставляет `published_at`. При таймауте или ошибке текущий проход прерывается, строка остаётся для следующей попытки. Падение после публикации до UPDATE приводит к повтору с прежним UUID (**at-least-once**).

Учебная конфигурация рассчитана на один gateway и один релей. Файл H2 лежит в `./data`, в Compose используется том `gateway-data`. Очистка опубликованных строк с исходным XML не настроена. У RabbitMQ нет постоянного тома, поэтому удаление контейнера брокера может привести к потере уже подтверждённых сообщений.

### Что произойдёт при повторе

| Получатель | Повтор события | Защита и эффект |
| --- | --- | --- |
| A · gateway | `ConversionCompleted` (аналог `JobCompleted`) | Один атомарный `UPDATE conversions ... WHERE id = ? AND status = 'PENDING'`. UUID — первичный ключ заявки. Первая доставка меняет одну строку, следующие — ноль. Сохраняются первый JSON и время. Повтор подтверждается без ошибки. |
| B · worker | `ConversionCompleted` | Worker публикует этот факт и не подписан на очередь результатов. Повтор к нему не попадает. Реальный вход — `ConversionSubmitted`. Его дубль может вызвать повторное вычисление и публикацию с новым временем, но эффект в A останется один. |
| B · worker в проекте саги | Повтор `ConversionSubmitted` или `ResultAvailable` | В одной транзакции с резервом или очисткой вставляем ключ в `processed` с `UNIQUE(consumer, event_type, conversion_id)`. При конфликте пропускаем действие и подтверждаем доставку. Повторное резервирование исключено. |

В проекте саги повтор `ConversionFailed` также не меняет конечную заявку. Для каждого типа факта предполагается один логический переход на UUID. Повтор HTTP POST создаёт новую заявку, поскольку клиентский ключ идемпотентности API не предусмотрен.

### Проверка

Из корня проекта с JDK 21 и Maven выполните

```sh
mvn -f conversion-api-gateway/pom.xml test
```

[DeliveryTest](conversion-api-gateway/src/test/java/com/example/converter/gateway/DeliveryTest.java) использует Spring и H2 в памяти. Тесты проверяют повтор одного результата и защиту от перезаписи другим, откат при нарушении ограничения outbox и сбой после публикации. В последнем тесте список имитирует брокер. Новый экземпляр релея читает ту же БД, отправляет вторую копию, ставит отметку и при следующем опросе ничего не отправляет. Из двух ответов обработчик применяет один.

### Kubernetes и Kompose

[Манифесты](k8s/) получены командой `kompose convert -f docker-compose.yml -o k8s/` (Kompose 1.37.0) из Compose ДЗ-10 до добавления тома H2. Для повторной генерации используйте отдельную папку, чтобы сохранить правки.

- Перенеслись три Deployment, переменные окружения, DNS-имя `rabbitmq` и два Service. Порты и targetPort совпали — 8080 для gateway, 5672 и 15672 для RabbitMQ. Worker сам подключается к брокеру, входной Service ему не нужен.
- Kompose превратил healthcheck RabbitMQ в livenessProbe. Вручную добавлены readinessProbe TCP на 5672 и HTTP на `/` gateway. У worker нет HTTP-сервера, прикладная проба для него не настроена.
- `depends_on: service_healthy` не задаёт порядок запуска в Kubernetes. Приложения повторяют подключение к брокеру, а заявки ждут в outbox. Готовность HTTP gateway не гарантирует готовность RabbitMQ.
- Вручную заданы теги образов, `IfNotPresent`, PVC для H2, `fsGroup` и стратегия `Recreate` для gateway и брокера. Нужен класс хранения по умолчанию. Локальные образы должны быть доступны узлам кластера. Учебные пароли из Compose следует заменить перед внешним развёртыванием.
- Service доступны внутри кластера. Для локального входа используйте port-forward, для постоянного внешнего адреса потребуется настроить Ingress или LoadBalancer.

```sh
docker build -t conversion-api-gateway:hw12 ./conversion-api-gateway
docker build -t xml-to-json-converter:hw12 ./xml-to-json-converter
kubectl apply -f k8s/
kubectl get pods,svc,pvc
kubectl port-forward service/conversion-api-gateway 8080:8080
# В другом терминале для RabbitMQ Management
kubectl port-forward service/rabbitmq 15672:15672
```

### Использование LLM

Codex проанализировал исходный код, спроектировал сагу, подготовил Mermaid, реализовал JDBC-репозиторий, обработчик, релей и тесты. Kompose сгенерировал исходные YAML. Правки после генерации внёс Codex, они перечислены выше. Отдельных ручных правок автора в этой итерации не было.

<details>
<summary>Итоговый промт пользователя (один запрос)</summary>

```text
Задача. Берём этот сервис и проектируем для него три вещи из пары 12: сагу с компенсациями, transactional outbox и идемпотентный обработчик.

Часть 1. Обязательно: README + схема

Сквозная операция из трёх и более шагов в вашем мире задач (или возьмите бизнес-сценарий: заказ → оплата → доставка → уведомление).
Сага. Таблица шагов:
Шаг Локальная транзакция Событие-факт Компенсация Видимое промежуточное состояние
Компенсация — для каждого шага, который уже что-то изменил. 3. Хореография или оркестрация — нарисуйте схему для одного варианта и объясните выбор (3–5 предложений): сколько участников, есть ли ветвления. 4. Outbox. Найдите в своём ДЗ-10 точку двойной записи (dual write): где код публикует событие после сохранения состояния. Опишите таблицу outbox (id, тип события, payload, created_at, published_at) и работу релея: как читает, как публикует, как помечает. 5. Идемпотентность. Что произойдёт, если JobCompleted (или JobFailed) доставят повторно — в сервис A и в сервис B. Как защищено: ключ идемпотентности, уникальный ключ в таблице processed, проверка статуса, upsert.

Часть 2. Код, три уровня

Уровень 1 — идемпотентный обработчик. Обработчик повтора + тест: одно и то же событие доставлено дважды — состояние не меняется, эффект один.
Уровень 2 — outbox. Добавьте базу (PostgreSQL или H2): факт и строка outbox пишутся в одной транзакции; релей-поллер публикует и помечает. Тест: релей упал после publish, до отметки — после перезапуска событие уйдёт повторно (at-least-once), консюмер это переживает.
Уровень 3 — бонус. kompose convert на compose из ДЗ-10 → манифесты Kubernetes + README «что перенеслось как есть, а что пришлось править руками» (порты Service, пробы, depends_on, вход извне).
Сдача. Ссылка на репозиторий: README.md с разделом «Сага, outbox, идемпотентность» + схема (Mermaid или картинка). Код — по желанию. LLM/агент использовать можно, как и раньше: что сделано агентом, что правками, итоговые промты — в README.

Критерии приёмки

сага — не меньше трёх шагов; компенсация есть у каждого шага, который изменил состояние; промежуточные состояния названы;
выбор хореографии или оркестрации обоснован;
outbox: факт и событие — в одной транзакции (на схеме и в тексте); релей описан;
идемпотентность: ответ «что будет при повторе» + механизм;
(код) тест на повторную доставку проходит.
```

</details>
