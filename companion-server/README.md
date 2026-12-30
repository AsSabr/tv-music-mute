# ПК-сервер для Режима 3 (TV MusicMute LAN Companion)

Опциональный локальный сервер для максимального качества удаления музыки в реальном времени (как в браузерном MusicMute).

## Быстрый старт (без GPU)

```bash
cd companion-server
python -m pip install -r requirements.txt
python server.py --host 0.0.0.0 --port 8765 --backend auto
```

Или на Windows просто запустите `start_server.bat`.

По умолчанию, если `torch`/`demucs` не установлены, сервер автоматически использует быстрый `spectral-ms-fast` (NumPy Mid/Side + STFT).

## Включение ИИ-модели Demucs (`htdemucs`)

Для полноценного разделения музыки и голоса (желательно с видеокартой NVIDIA CUDA):

```bash
python -m pip install torch torchaudio demucs
python server.py --host 0.0.0.0 --port 8765 --backend demucs --keep-sfx 0.12
```

## Подключение с Google TV / Android TV

1. Узнайте локальный IP вашего ПК (`ipconfig` в Windows, например `192.168.1.42`).
2. Разрешите порт `8765` (TCP) в брандмауэре Windows для частной сети.
3. В приложении на ТВ откройте **Настройки → Режим 3** и введите:
   `ws://192.168.1.42:8765/ws`
4. Нажмите **«Проверить связь с ПК»**.
5. На главном экране выберите **«3. ПК-сервер (ИИ / Wi-Fi)»**.

> Если ПК выключен, при включённой опции «Автопереход на локальный режим» ТВ автоматически переключится на локальный Режим 1.
