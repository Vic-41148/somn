package dev.vic41148.somn.feature.tracking.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale

/** Russian labels after a bullet start lowercase: "→ Стабильно • нет дефицита". */
internal fun String.lowercaseFirst(): String =
    replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }

@Composable
internal fun String.localized(): String {
    if (Locale.current.language != "ru") return this
    russian[this]?.let { return it }
    Regex("""^(\d+) epochs recorded$""").find(this)?.let {
        return "Записано эпох: ${it.groupValues[1]}"
    }
    return this
}

private val russian = mapOf(
    "Somn" to "Somn",
    "Good night, sleep tight" to "Спокойной ночи",
    "Battery optimization is on" to "Оптимизация батареи включена",
    "Overnight tracking may stop." to "Ночное отслеживание может остановиться.",
    "Fix" to "Исправить",
    "Microphone is off" to "Микрофон выключен",
    "Allow microphone" to "Разрешить микрофон",
    "Continue anyway" to "Всё равно продолжить",
    "sleep duration" to "длительность сна",
    "Tap the moon to start tracking your first night of sleep." to "Нажмите на луну, чтобы начать отслеживание первой ночи сна.",
    "Open wind-down toolkit" to "Открыть инструменты для подготовки ко сну",
    "Today" to "Сегодня",
    "Tomorrow" to "Завтра",
    "Set an alarm" to "Установить будильник",
    "Good Morning!" to "Доброе утро!",
    "Notes (optional)" to "Заметки (необязательно)",
    "How was your night?" to "Как прошла ночь?",
    "Done" to "Готово",
    "Live Movement" to "Движение в реальном времени",
    "Wake Up" to "Проснуться",
    "Stop tracking" to "Остановить отслеживание",
    "Tracking Your Sleep" to "Отслеживание сна",
    "Calibrating Sonar…" to "Калибровка сонара…",
    "Sonar mode: high battery usage" to "Режим сонара расходует больше батареи",
    "Sonar active: contactless sensing" to "Сонар включён, бесконтактное измерение",
    "Place your phone on the bed. Then relax." to "Положите телефон на кровать. Затем расслабьтесь.",
    "Sleep Stages" to "Фазы сна",
    "Awake" to "Бодрствование",
    "Light" to "Лёгкий",
    "Deep" to "Глубокий",
    "Sleep Stats" to "Показатели сна",
    "Duration" to "Длительность",
    "Efficiency" to "Эффективность",
    "Deep Sleep" to "Глубокий сон",
    "Wake Events" to "Пробуждения",
    "Audio Events" to "Звуковые события",
    "Snoring" to "Храп",
    "Coughs" to "Кашель",
    "Talking" to "Разговоры во сне",
    "How do you feel?" to "Как вы себя чувствуете?",
    "Exhausted" to "Истощённо",
    "Tired" to "Усталость",
    "Okay" to "Нормально",
    "Good" to "Хорошо",
    "Great" to "Отлично",
    "We set the acoustic baseline (60s). Keep still…" to "Мы определяем акустический фон в течение 60 секунд. Не двигайтесь…",
    "Microphone is off — audio events, snoring and breathing analysis are disabled for this session." to "Микрофон выключен. Звуковые события, храп и анализ дыхания для этого сеанса недоступны.",
    "Tracking stopped early. This session may be missing data from later in the night." to "Отслеживание завершилось раньше. В этом сеансе могут отсутствовать данные за позднюю часть ночи.",
    "Unusual breathing patterns detected" to "Обнаружены необычные паттерны дыхания",
    "We noticed frequent coughing during the night. Monitor your symptoms." to "Мы заметили частый кашель ночью. Понаблюдайте за симптомами.",
    "Microphone access is off, so audio events, snoring and breathing analysis were not recorded. Sleep stages still come from motion." to "Доступ к микрофону выключен, поэтому звуковые события, храп и анализ дыхания не записывались. Фазы сна всё ещё определяются по движению.",
    "Last Night" to "Прошлая ночь",
    "This Week" to "Эта неделя",
    "Wind down" to "Подготовка ко сну",
    "Smart Alarm" to "Умный будильник",
    "Weekly Rhythm" to "Недельный ритм",
    "Morning Ready" to "Готовность утром",
    "Sleep Debt" to "Дефицит сна",
    "Score" to "Оценка",
    "Sleep" to "Сон",
    "Wakes" to "Пробуждения",
    "Nights" to "Ночи",
    "Incomplete Night" to "Неполная ночь",
    "Oversleep Detected" to "Обнаружен избыток сна",
    "This session ran well beyond your target sleep duration. Oversleeping can " +
        "leave you groggy. Consider a consistent wake time even on rest days." to
        "Этот сеанс значительно длиннее вашей цели по сну. Избыток сна может оставить ощущение разбитости. Старайтесь просыпаться в одно и то же время даже в выходные.",
    "Health Alert" to "Предупреждение о здоровье",
    "REM" to "БДГ",
    "Session Type" to "Тип сеанса",
    "Luteal phase: efficiency typically dips while temperature runs high. plan an extra 20 minutes in bed this week." to
        "Лютеиновая фаза: эффективность сна обычно снижается, а температура тела повышена. Заложите в этом неделе дополнительные 20 минут на сон.",
    "Pre-menstruation: the hardest sleep nights of the cycle are hormonal, not a regression. Plan an extra 20 minutes in bed." to
        "Перед менструацией самые тяжёлые ночи сна связаны с гормонами, а не с регрессом. Заложите дополнительные 20 минут на сон.",
    "Main Sleep" to "Основной сон",
    "Nap" to "Дневной сон",
    "Commute" to "Сон в дороге",
    "Shift Work" to "Сменная работа",
    "Microphone off" to "Микрофон выключен",
    "Hide details" to "Скрыть подробности",
    "Why this verdict" to "Почему такой вывод",
    "Not enough data yet" to "Пока недостаточно данных",
    "None" to "Нет",
    "Next alarm" to "Следующий будильник",
    "Sleep debt trend" to "Динамика дефицита сна",
    "Ready" to "Высокая готовность",
    "Steady" to "Обычная готовность",
    "Rest" to "День восстановления",
    "Last night" to "Прошлая ночь",
    "Sleep debt" to "Дефицит сна",
    "Consistency" to "Регулярность",
    "Overnight vitals" to "Ночные показатели здоровья",
    "Yesterday's activity" to "Вчерашняя активность",
    "Improving" to "Снижается",
    "Stable" to "Стабильно",
    "Worsening" to "Растёт",
    "Mild" to "Небольшой",
    "Moderate" to "Умеренный",
    "Severe" to "Выраженный"
)
