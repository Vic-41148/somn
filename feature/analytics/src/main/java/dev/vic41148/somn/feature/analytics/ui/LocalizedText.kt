package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale

/**
 * Localizes domain display names and the few labels the analytics screens assemble in
 * code. Kept next to the screens (like the tracking/onboarding equivalents) because the
 * domain enums carry English display names and cannot depend on Android resources.
 */
@Composable
internal fun String.localized(): String {
    if (Locale.current.language != "ru") return this
    russian[this]?.let { return it }
    if (startsWith("Usual ")) return "Обычно " + removePrefix("Usual ")
    Regex("""^Duration: (\d+)h (\d+)m$""").find(this)?.let {
        return "Длительность: ${it.groupValues[1]} ч ${it.groupValues[2]} мин"
    }
    if (startsWith("The export failed: ")) return "Не удалось экспортировать: " + removePrefix("The export failed: ")
    if (startsWith("The share failed: ")) return "Не удалось поделиться: " + removePrefix("The share failed: ")
    if (startsWith("Track sleep. Your ")) {
        return "Отслеживайте сон — отчёт появится здесь. Отчёты доступны, пока сохраняются данные."
    }
    Regex("""^Needs (\d+)\+ nights with vitals$""").find(this)?.let {
        return "Нужно минимум ${it.groupValues[1]} ночи с данными"
    }
    return this
}

/** Russian labels after a colon start lowercase: "Достоверность: высокая". */
internal fun String.lowercaseFirst(): String =
    replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }

/** "1 ночь / 2 ночи / 5 ночей" for RU, "1 night / 5 nights" otherwise. */
@Composable
internal fun nightsLabel(count: Int): String {
    if (Locale.current.language != "ru") {
        return if (count == 1) "1 night" else "$count nights"
    }
    return when {
        count % 10 == 1 && count % 100 != 11 -> "$count ночь"
        count % 10 in 2..4 && count % 100 !in 12..14 -> "$count ночи"
        else -> "$count ночей"
    }
}

private val russian = mapOf(
    // Session types
    "Main Sleep" to "Основной сон",
    "Nap" to "Дневной сон",
    "Commute" to "Сон в дороге",
    "Shift Work" to "Сменная работа",
    "All" to "Все",
    // Score tiers
    "Great" to "Отлично",
    "Good" to "Хорошо",
    "Fair" to "Удовлетворительно",
    "Poor" to "Плохо",
    // Mood
    "Exhausted" to "Измотан",
    "Tired" to "Устал",
    "Okay" to "Нормально",
    // Trends
    "Score" to "Оценка",
    "Duration" to "Длительность",
    "Efficiency" to "Эффективность",
    "Deep Sleep" to "Глубокий сон",
    "REM Sleep" to "БДГ-сон",
    "Sleep" to "Сон",
    "Week" to "Неделя",
    "Month" to "Месяц",
    "Year" to "Год",
    "Latest" to "Сейчас",
    "Average" to "В среднем",
    "Best" to "Лучший",
    "Change" to "Изменение",
    "Target" to "Цель",
    // Cycle phases
    "Menstrual" to "Менструальная",
    "Follicular" to "Фолликулярная",
    "Ovulation" to "Овуляция",
    "Luteal" to "Лютеиновая",
    "Premenstrual" to "Предменструальная",
    "Cramps and pain may fragment sleep. This is biological, not a sleep problem." to
        "Спазмы и боль могут прерывать сон. Это биология, а не нарушение сна.",
    "Best sleep window of the cycle: faster onset, higher efficiency." to
        "Лучшее окно сна в цикле: быстрее засыпание, выше эффективность.",
    "Sleep often improves around ovulation." to "Во время овуляции сон часто улучшается.",
    "Body temperature elevated, REM reduced. Sleep feels heavy but may be less restorative." to
        "Температура тела повышена, БДГ-сна меньше. Сон кажется тяжёлым и менее восстанавливающим.",
    "Worst sleep quality of the cycle. More awakenings, lighter sleep. This is hormonal." to
        "Худшее качество сна в цикле: больше пробуждений, сон более поверхностный. Причина гормональная.",
    // Chronotype and confidence
    "Not assessed" to "Не определён",
    "Definite Morning" to "Определённо жаворонок",
    "Moderate Morning" to "Умеренный жаворонок",
    "Intermediate" to "Промежуточный",
    "Moderate Evening" to "Умеренная сова",
    "Definite Evening" to "Определённо сова",
    "Insufficient data" to "Недостаточно данных",
    "Low" to "Низкая",
    "Moderate" to "Средняя",
    "High" to "Высокая",
    "Results agree" to "Результаты совпадают",
    "Results differ: possible social jet lag" to "Результаты расходятся: возможен социальный джетлаг",
    "Not enough data yet" to "Пока недостаточно данных",
    // Social jet lag risk
    "None" to "Нет",
    "Mild" to "Низкий",
    // Seasons
    "Spring" to "Весна",
    "Summer" to "Лето",
    "Autumn" to "Осень",
    "Winter" to "Зима",
    "Winter Hypersomnia" to "Зимняя гиперсомния",
    "Summer Insomnia" to "Летняя бессонница",
    "Stable" to "Стабильно",
    "Insufficient Data" to "Недостаточно данных",
    // Vitals chips
    "Average HR" to "Средний пульс",
    "Resting HR" to "Пульс в покое",
    "HRV" to "ВСР",
    "Min SpO2" to "Мин. SpO₂",
    "SpO2" to "SpO₂",
    "Skin temperature" to "Температура кожи",
    "Skin temp" to "Температура кожи",
    // Explanations assembled in the UI layer
    "Track a few more nights. Include at least one weekend night. " +
        "Your chronotype, social jet lag, and seasonal patterns appear here." to
        "Отслеживайте сон ещё несколько ночей, включая хотя бы одну ночь выходного дня. " +
        "Здесь появятся ваш хронотип, социальный джетлаг и сезонные закономерности.",
    "The app needs nights on weekdays and weekends to compare your midpoints. " +
        "Weekend tracking fills this gap." to
        "Для сравнения середины сна нужны ночи и в будни, и в выходные. " +
        "Отслеживание в выходные заполнит этот пробел.",
    "There is not enough cross-season data yet." to "Пока недостаточно данных за разные сезоны.",
    // Manual entry
    "Add a missed night" to "Добавить пропущенную ночь",
    "You forgot to start tracking. Enter the best times you remember. " +
        "The app stores only the bed and wake times. It has no sensor data. " +
        "It estimates the score from duration alone." to
        "Вы забыли включить отслеживание. Укажите время, которое помните. " +
        "Приложение сохранит только время сна, без данных датчиков, " +
        "и оценит сон только по длительности.",
    "Bed time" to "Время отхода ко сну",
    "Wake time" to "Время пробуждения",
    "Wake time cannot be in the future." to "Время пробуждения не может быть в будущем.",
    "Wake time must be at least 15 minutes after the bed time." to
        "Пробуждение должно быть минимум через 15 минут после отхода ко сну.",
    "A manual night cannot be longer than 24 hours." to "Ночь не может длиться больше 24 часов.",
    "The night appears in History and Trends like any other session." to
        "Ночь появится в истории и динамике как обычный сеанс.",
    // Reports
    "No nights in this period yet." to "За этот период пока нет ночей.",
    "The app saved the file. Share it from any file manager. Or use Share below." to
        "Файл сохранён. Его можно отправить из любого файлового менеджера или кнопкой ниже.",
    "Saving:" to "Сохранение:",
    "Saving…" to "Сохранение…",
    "Save PDF" to "Сохранить PDF",
    "Share the sleep report" to "Поделиться отчётом о сне",
    "Track a few more nights to see trends over time." to
        "Отслеживайте сон ещё несколько ночей, чтобы увидеть динамику.",
    // Vitals
    "Connect a wearable in Settings through Health Connect. " +
        "Your resting heart rate, HRV, oxygen, and skin temperature " +
        "appear here against your own usual range." to
        "Подключите носимое устройство в настройках через Health Connect. " +
        "Пульс в покое, ВСР, кислород и температура кожи будут сравниваться с вашей обычной нормой.",
    "Ranges are your own last 14 nights. They are not population " +
        "averages. A flag means you moved from your usual. " +
        "It does not mean that a number is wrong." to
        "Диапазоны рассчитаны по вашим последним 14 ночам, это не среднестатистические нормы. " +
        "Отметка означает отклонение от вашей нормы, а не ошибку в показателе.",
    // Session detail
    "Collapse tags" to "Свернуть метки",
    "Expand tags" to "Развернуть метки",
    "Collapse timeline" to "Свернуть шкалу",
    "Expand timeline" to "Развернуть шкалу",
    "No recording kept for this event." to "Для этого события запись не сохранена.",
    "No tags yet. They appear here after your first tagged night." to
        "Меток пока нет. Они появятся после первой ночи с метками.",
    "Could not play this recording." to "Не удалось воспроизвести запись.",
    "Recording file is missing." to "Файл записи отсутствует."
)
