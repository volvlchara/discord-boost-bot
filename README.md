# BoostBot — Discord-бот бустов (Java)

## Что нужно на хостинге
- Java 17 или новее
- Токен бота в переменной окружения `DISCORD_BOT_TOKEN`
- В Discord Developer Portal → ваш бот → Bot включён **Server Members Intent**

## Быстрый запуск (готовый файл)
```
export DISCORD_BOT_TOKEN=ваш_токен      # Windows: set DISCORD_BOT_TOKEN=ваш_токен
java -jar boost-bot.jar
```
Бот создаст папку `data/` рядом с собой — там хранятся настройки (цель, где висит сообщение). Не удаляйте её при обновлении.

## Сборка из исходников (если нужно менять код)
Нужен Maven:
```
mvn package -DskipTests
java -jar target/boost-bot.jar
```

## Команды (только для администраторов)
- `/boosts [цель]` — отправить сообщение с бустами в канал (одно на сервер, обновляется само)
- `/deleteboost` — удалить сообщение, чтобы отправить его в другой канал
- `/boosts-goal цель` — изменить цель по бустам
