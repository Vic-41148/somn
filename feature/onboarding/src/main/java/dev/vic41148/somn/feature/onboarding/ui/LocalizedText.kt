package dev.vic41148.somn.feature.onboarding.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale

/** Russian values after a colon start lowercase: "Ваш хронотип: определённо сова". */
internal fun String.lowercaseFirst(): String =
    replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }

@Composable
internal fun String.localized(): String {
    if (Locale.current.language != "ru") return this
    russian[this]?.let { return it }
    // Values assembled in code rather than resource placeholders.
    if (startsWith("Cycle length: ")) {
        return "Длина цикла: " + removePrefix("Cycle length: ").replace(" days", " дн.")
    }
    Regex("""^Age (\d+): we will calibrate your targets for this age group\.$""").find(this)?.let {
        return "Возраст ${it.groupValues[1]}. Мы настроим цели сна для этой возрастной группы."
    }
    return this
}

private val russian = mapOf(
    "Back" to "Назад",
    "Continue" to "Продолжить",
    "Skip" to "Пропустить",
    "Biological sex" to "Биологический пол",
    "When were you born?" to "Когда вы родились?",
    "Your chronotype" to "Ваш хронотип",
    "Life stage" to "Этап жизни",
    "Cycle details" to "Сведения о цикле",
    "Which trimester?" to "Какой триместр?",
    "Neurodivergent sleep" to "Сон при нейроотличиях",
    "ADHD mode" to "Режим СДВГ",
    "Autism / sensory-sensitive mode" to "Сенсорный режим",
    "Sleep goal" to "Цель по сну",
    "per night" to "за ночь",
    "Somn" to "Somn",
    "Get Started" to "Начать",
    "Start Tracking" to "Начать отслеживание",
    "Enabled" to "Включён",
    "5h" to "5 ч",
    "12h" to "12 ч",
    "Female" to "Женский",
    "Male" to "Мужской",
    "Prefer not to say" to "Не указывать",
    "Default" to "По умолчанию",
    "Cycling" to "Менструальный цикл",
    "Menstrual Cycling" to "Менструальный цикл",
    "Pregnant" to "Беременность",
    "Postpartum" to "Послеродовой период",
    "Perimenopause" to "Перименопауза",
    "Menopause" to "Менопауза",
    "Post-menopause" to "Постменопауза",
    "Post-Menopause" to "Постменопауза",
    "Standard sleep tracking" to "Стандартное отслеживание сна",
    "Active menstrual cycle tracking with phase-aware scoring" to "Отслеживание цикла с оценкой по фазам",
    "Trimester-aware scoring and safe sleep guidance" to "Оценка с учётом триместра и безопасные рекомендации",
    "Fragmentation-focused tracking with PPD risk monitoring" to "Контроль фрагментации сна и риска послеродовой депрессии",
    "Vasomotor event detection and REM disruption alerts" to "Выявление приливов и предупреждения о нарушениях БДГ",
    "Temperature spike flagging and adjusted scoring" to "Отслеживание скачков температуры и скорректированная оценка",
    "Age-calibrated scoring with hormonal context" to "Оценка с учётом возраста и гормонального фона",
    "When did your last period start?" to "Когда началась последняя менструация?",
    "Select your birth date" to "Выберите дату рождения",
    "This enables hormonal context for your sleep. For example, menstrual cycles directly alter sleep architecture, so we can adjust your scores accordingly." to "Это позволяет учитывать гормональные факторы сна. Например, менструальный цикл напрямую влияет на структуру сна, поэтому мы можем точнее рассчитывать показатели.",
    "Your age sets the healthy sleep duration and the deep sleep targets. A 65-year-old needs different sleep than a 25-year-old. We calibrate for that." to "Возраст определяет здоровую длительность сна и цель для глубокого сна. Потребности в 65 и в 25 лет различаются, поэтому мы учитываем это.",
    "Each stage has unique hormonal effects on sleep. We will adjust your scores to show what is healthy for your body right now." to "Каждый этап по-своему влияет на сон через гормоны. Мы скорректируем показатели, чтобы они отражали норму для вашего организма сейчас.",
    "ADHD and autism have distinct, measurable effects on sleep. Enable these modes to adjust how we score and interpret your data. your patterns are valid, not problems to fix." to "СДВГ и аутизм заметно влияют на сон. Включите подходящие режимы — настроим оценку и подсказки под вас. Ваш сон не проблема, которую нужно исправлять.",
    "Delayed chronotype is neurological, not behavioral. We will not penalize a consistent 1 AM bedtime." to "Поздний хронотип — особенность нервной системы, а не привычка. Не будем снижать оценку за стабильный отход ко сну в час ночи.",
    "Sensory differences can affect sleep onset. We provide gentler alarms and scoring that does not penalize you." to "При сенсорных особенностях засыпать бывает сложнее. Предложим более мягкие будильники и оценку без штрафов.",
    "- Consistency scored against your pattern, not societal norms\n- Medication timing tracking enabled\n- Wind-down support tailored for ADHD" to "- Стабильность оценивается относительно вашего ритма\n- Доступно отслеживание времени приёма лекарств\n- Поддержка перед сном с учётом СДВГ",
    "- Vibration-only alarm option\n- Sleep environment checklist for sensory needs\n- Non-judgmental scoring calibrated to your patterns" to "- Режим будильника только с вибрацией\n- Чек-лист среды для сна с учётом сенсорных потребностей\n- Оценка, настроенная под ваш ритм",
    "With no commitments, what time do you naturally wake?" to "Если у вас нет обязательств, во сколько вы обычно просыпаетесь?",
    "With no commitments, what time do you go to bed?" to "Если у вас нет обязательств, во сколько вы обычно ложитесь спать?",
    "How alert do you feel in the first 30 minutes after waking?" to "Насколько бодро вы чувствуете себя в первые 30 минут после пробуждения?",
    "At what time of day do you feel your best?" to "В какое время дня вы чувствуете себя лучше всего?",
    "Are you a morning or an evening person?" to "Вы скорее жаворонок или сова?",
    "Before 6:30 AM" to "До 6:30",
    "After 11:00 AM" to "После 11:00",
    "Before 9:00 PM" to "До 21:00",
    "After 1:45 AM" to "После 1:45",
    "Very alert" to "Очень бодро",
    "Fairly alert" to "Довольно бодро",
    "Fairly groggy" to "Слегка сонно",
    "Very groggy" to "Очень сонно",
    "Definitely morning" to "Определённо жаворонок",
    "More morning than evening" to "Скорее жаворонок",
    "Neither" to "Ни то ни другое",
    "More evening than morning" to "Скорее сова",
    "Definitely evening" to "Определённо сова",
    "Your circadian genes set your chronotype. It is not a lifestyle choice. We will score your consistency against your natural pattern, not a universal ideal." to "Ваш хронотип определяется циркадными генами, а не образом жизни. Мы будем оценивать стабильность относительно вашего естественного ритма.",
    "We will calibrate your sleep targets and the consistency scoring to match." to "Мы настроим цели по сну и оценку стабильности под ваш хронотип."
)
