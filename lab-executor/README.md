# Изолированный лабораторный исполнитель AFINA-004

- `executor.py` — ограниченное задание: встроенный синтетический скрипт
  `experiments/pause_experiment.py` и вход `synthetic_sequences.json`, либо
  зарегистрированный через control plane Athena-authored эксперимент с
  отдельными разрешёнными именем скрипта/входа; лимиты
  CPU/памяти/срока/диска/бюджета, SHA-256 провенанс, кэш по
  `jobId` + отпечатку запроса (ошибка остаётся ошибкой, изменённый запрос с тем
  же id — `job_id_conflict`, бюджет списывается один раз), отмена/тайм-аут,
  `purged` после забывания. Режим `--docker`: `python:3.11-slim`,
  `--network none`, `--read-only`, `--user 1000:1000`,
  `--tmpfs /work:size=32m,uid=1000,gid=1000`, `--cpus 1`, `--memory 256m`,
  без монтирования рабочих каталогов; скрипт и вход передаются через stdin.
- `executor_server.py` — HTTPS control plane для телефона (Bearer-токен,
  сертификат с закреплённым SHA-256 в модуле); задания всегда идут в Docker.
  `POST /v1/experiments` — статическая проверка кода (AST: белый список
  импортов, запрет dunder/опасных имён, `open` только для входа задания и
  `result.json`), сохранение и проверка SHA-256; `POST /v1/jobs`,
  `GET /v1/jobs/{id}`, `POST /v1/jobs/{id}/cancel`, `DELETE /v1/jobs/{id}`,
  `GET /v1/health`. Отмена вне активного потока записывает `cancelled` и
  останавливает контейнер `docker kill`; удаление очищает рабочую папку и
  оставляет только `purged.json` для аудита.
- `make_lab_cert.py` — самоподписанный сертификат стенда (не ключ подписи
  Afina) и SHA-256 отпечаток DER для пина.
- `generate_inputs.py` — детерминированный синтетический набор.
- Тесты: `python test_executor.py` и `python test_executor_server.py`
  (нужен Docker с образом `python:3.11-slim`).
- Протокол для телефона: `python executor_server.py --root <вне repo> --port 8444
  --cert <cert.pem> --key <key.pem> --token-file <файл токена>`.

Задержка в эксперименте равна порогу ожидания; это синтетический порог, а не
измерение отклика Core или телефона. Реальная речь и микрофон не используются.
