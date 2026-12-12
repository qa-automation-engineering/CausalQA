# CausalQA 1.0.1

Сравнение версий backend-системы, поиск бизнес-регрессий и сохранение доказательств для воспроизведения.

Архив содержит готовое приложение, средства запуска, примеры и инструкции. Установите **Java 21**, откройте терминал в распакованной папке и выполните:

```sh
java -jar causalqa.jar serve
```

Откройте локальный адрес из терминала. **Run comparison** обнаружит намеренно внесённую ошибку возврата. Выбор **Clean control** позволит проверить исправный вариант. Остановка — **Ctrl+C**.

**[Первый запуск по шагам](docs/quickstart_RU.md)** · **[English](README.md)** · [Подробное руководство](docs/guide.md) · [Подключение приложения](docs/workflows.md)

Windows: `.\Start-CausalQA.ps1`. Linux: `./start.sh`. Если порт занят: `java -jar causalqa.jar serve --port 0`.

Результаты сохраняются в `causalqa-runs`. Свои планы сохраняйте в **Projects**. Для автономного просмотра скачайте HTML-отчёт. JSON-ответ CLI содержит полный путь `reportPath`.

В `distribution.json` указаны исходный коммит и SHA-256 каждого файла. Подтверждение проверок публикуется отдельным архивом **CausalQA-verification.zip**, рядом с **SHA256SUMS**. [Исходники и релизы](https://github.com/qa-automation-engineering/CausalQA).

[Лицензия MIT](LICENSE) · [Безопасность](SECURITY.md)
