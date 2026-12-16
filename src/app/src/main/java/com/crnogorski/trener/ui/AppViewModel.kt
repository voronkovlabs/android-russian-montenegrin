package com.crnogorski.trener.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.crnogorski.trener.BuildConfig
import com.crnogorski.trener.data.AppDb
import com.crnogorski.trener.data.CardEntity
import com.crnogorski.trener.data.CheckupEntity
import com.crnogorski.trener.data.Complaint
import com.crnogorski.trener.data.ComplaintReason
import com.crnogorski.trener.data.ComplaintStore
import com.crnogorski.trener.data.ComplaintVerdict
import com.crnogorski.trener.data.Config
import com.crnogorski.trener.data.Stress
import com.crnogorski.trener.data.Journal
import com.crnogorski.trener.data.Touch
import com.crnogorski.trener.data.Trace
import com.crnogorski.trener.data.DayStatEntity
import com.crnogorski.trener.data.Excluded
import com.crnogorski.trener.data.Exercise
import com.crnogorski.trener.data.Glossary
import com.crnogorski.trener.data.LessonProgressEntity
import com.crnogorski.trener.data.LessonRef
import com.crnogorski.trener.data.gateBefore
import com.crnogorski.trener.data.LessonRepository
import com.crnogorski.trener.data.LocalCheck
import com.crnogorski.trener.data.MatchPair
import com.crnogorski.trener.data.IDEA_REASON
import com.crnogorski.trener.data.NOTE_REASON
import com.crnogorski.trener.data.MY_PHRASE_REASON
import com.crnogorski.trener.data.PHRASE_REASON
import com.crnogorski.trener.data.Pace
import com.crnogorski.trener.data.ProgressStore
import com.crnogorski.trener.data.StoryChunk
import com.crnogorski.trener.data.StoryMode
import com.crnogorski.trener.data.StoryProgressEntity
import com.crnogorski.trener.data.StoryRef
import com.crnogorski.trener.data.VerdictCache
import com.crnogorski.trener.data.Ijekavica
import com.crnogorski.trener.data.WidgetWord
import com.crnogorski.trener.data.WidgetWords
import com.crnogorski.trener.data.WordEmoji
import com.crnogorski.trener.data.WordPicture
import com.crnogorski.trener.data.VocabForm
import com.crnogorski.trener.data.VocabFile
import com.crnogorski.trener.data.VocabKind
import com.crnogorski.trener.data.VocabRepository
import com.crnogorski.trener.notify.News
import com.crnogorski.trener.notify.Replies
import com.crnogorski.trener.data.VocabWord
import com.crnogorski.trener.data.VoiceRecorder
import com.crnogorski.trener.data.exerciseFor
import com.crnogorski.trener.data.flipFor
import com.crnogorski.trener.data.formFlipFor
import com.crnogorski.trener.data.matchExercise
import com.crnogorski.trener.data.matchPairFor
import com.crnogorski.trener.data.needsModelCheck
import com.crnogorski.trener.data.referenceAnswer
import com.crnogorski.trener.data.typeName
import com.crnogorski.trener.net.CheckResult
import com.crnogorski.trener.net.GithubIssues
import com.crnogorski.trener.net.HaikuChecker
import com.crnogorski.trener.net.Release
import com.crnogorski.trener.data.Content
import com.crnogorski.trener.net.LessonPack
import com.crnogorski.trener.net.Updater
import com.crnogorski.trener.net.Verdict
import com.crnogorski.trener.srs.Scheduler
import com.crnogorski.trener.widget.FlipWidget
import com.crnogorski.trener.widget.WordWidget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class LessonCard(
    val ref: LessonRef,
    val done: Boolean,
    val score: String?,
    /**
     * Урок заперт этим тестом раздела (`LessonRef.test`): пока тест не пройден,
     * урок не открывается. `null` — открыт.
     */
    val gate: LessonRef? = null,
    /**
     * Первый урок запертого раздела: у него кнопка «Перейти сюда» — строгий
     * тест [gate], сдал — раздел открыт (Катя, 01.10.2026).
     */
    val jumpHere: Boolean = false
)

/**
 * Вкладка главного экрана. Уроки и истории — разные занятия, мешать их в одном
 * списке незачем.
 *
 * [Today] стоит первой и открывается по умолчанию: смысл ежедневного задания
 * в том, чтобы не выбирать. Остальные три — для тех дней, когда выбрать
 * хочется.
 */
enum class HomeTab { Today, Lessons, Stories, Words }

/** Раздел главного экрана: заголовок и уроки под ним, в порядке из `index.json`. */
data class LessonGroup(
    val title: String,
    val cards: List<LessonCard>
) {
    val done: Int get() = cards.count { it.done }
}

/**
 * Одно направление словаря на главном экране.
 *
 * [due] — сколько карточек просрочено, [fresh] — сколько новых слов ещё можно
 * взять сегодня, [ready] — сколько можно прогнать вне расписания, [learned] —
 * сколько уже выучено (десять верных ответов, см. `VocabRepository.LEARNED`).
 *
 * Новых слов в день намеренно немного: карточке нужно 8–10 встреч, и обещать
 * себе больше десятка слов в день значит копить долг.
 */
data class VocabTrack(
    val due: Int = 0,
    val fresh: Int = 0,
    val ready: Int = 0,
    val learned: Int = 0,
    val started: Int = 0,
    val total: Int = 0
)

/**
 * Два направления, две плашки.
 *
 * [toTarget] — с русского на черногорский: назвать слово, поставить его в
 * форму. [toNative] — обратно: понять услышанное или прочитанное. Это разное
 * знание и держится оно по-разному, поэтому и очереди раздельные.
 */
data class VocabTracks(
    val toTarget: VocabTrack = VocabTrack(),
    val toNative: VocabTrack = VocabTrack()
)

/**
 * Отрезки истории, предложенные на сегодня.
 *
 * Истории в общую сессию не подмешиваются: у них свой экран, свой цикл
 * «послушал — сказал — открылся перевод» и требование говорить вслух. Поэтому
 * они идут хвостом — отдельным шагом после упражнений. Заодно это удобно:
 * в транспорте или при людях хвост просто пропускают, а занятие всё равно
 * считается сделанным.
 */
data class StoryStep(
    val id: String,
    val title: String,
    val mode: StoryMode,
    /** Сколько отрезков предлагаем сегодня. */
    val chunks: Int,
    /** Сколько осталось в истории всего. */
    val left: Int
)

/**
 * Ежедневное задание — то, что делают, когда не хотят выбирать.
 *
 * Ограничено минутами, а не числом упражнений ([minutes]): двадцать заданий на
 * выбор варианта и двадцать на чтение вслух — это разное время, и обещать
 * «двадцать заданий в день» значит обещать неизвестно что. Сколько какой тип
 * занимает, приложение замеряет само (`Pace`).
 *
 * [spent] — сколько минут уже потрачено сегодня, на любые занятия, не только
 * на ежедневное. [estimate] — во сколько минут оценено набранное.
 */
data class DailyPlan(
    val items: List<SessionItem> = emptyList(),
    val review: Int = 0,
    val words: Int = 0,
    val lesson: Int = 0,
    val lessonTitle: String = "",
    val story: StoryStep? = null,
    val minutes: Int = Pace.DEFAULT_MINUTES,
    val spent: Int = 0,
    /** Чем сегодняшнее занятие отличается от вчерашнего. */
    val accent: DailyAccent = DailyAccent.Plain,
    val estimate: Int = 0,
    /** Сколько секунд бюджета осталось. Не минут: округление врало бы у нуля. */
    val left: Int = 0
) {
    /** Бюджет на сегодня выбран — можно и дальше, но уже сверх нормы. */
    val full: Boolean get() = left <= 0

    /**
     * «Сегодня брать нечего»: упражнений не набралось, а время ещё осталось.
     *
     * Ровно то состояние, которое показывает плашка на главном, — считается
     * здесь, а не порознь в двух местах: от него зависит и надпись, и заставка,
     * и разойтись они не должны. Отличается от `full` тем, чем кончился день:
     * там вышло время, тут — материал.
     */
    val nothingLeft: Boolean get() = items.isEmpty() && !full
}

/**
 * Сводка для главного экрана: одна строка, по нажатию — полный отчёт.
 *
 * Отдельный кусочек, а не весь [StatsState]: главный экран пересобирается
 * после каждого занятия, и тянуть ради строки все тридцать дней и весь курс
 * незачем.
 */
data class StatsBrief(
    val todayMinutes: Int = 0,
    val todayAnswers: Int = 0,
    val totalMinutes: Int = 0,
    val totalSessions: Int = 0,
    val streak: Int = 0
)

/**
 * Заставка после ежедневного задания.
 *
 * Собирается один раз, в момент, когда занятие уже записано: числа тут те же,
 * что в отчёте, но за сегодня и за это занятие. Держать её в состоянии сессии
 * нельзя — сессия к тому времени закрыта.
 */
data class SplashState(
    /** Черногорская фраза и её перевод: меняются по тому, чем кончился день. */
    val phrase: String,
    val gloss: String,
    val streak: Int,
    /** Минут за сегодня — всё занятие целиком, не только это. */
    val minutes: Int,
    /** Заданий в этом занятии и доля верных с первого раза. */
    val answers: Int,
    val accuracy: Int,
    /** Строка мелким под числами: слова и курс. */
    val footer: String
)

/**
 * Отчёт по занятиям.
 *
 * [today] и [total] — одна и та же форма строки: сегодняшний день и сумма всех
 * дней. [days] — ровно тридцать дней подряд, **включая пустые**: без них график
 * молча склеивал бы пропуски и показывал занятия там, где их не было.
 *
 * Всё остальное — состояние «прямо сейчас», а не история: сколько уроков курса
 * закрыто, сколько слов заведено и выучено, сколько карточек просрочено. Копить
 * это по дням незачем — оно и так восстанавливается из базы в любой момент.
 */
/**
 * Отрезок занятий для сравнения «было — стало».
 *
 * Считается по **дням занятий, а не по календарным неделям**: пропуски тогда
 * не искажают сравнение, и в обеих колонках стоит одинаковое количество
 * работы, а не одинаковое количество прошедшего времени.
 */
data class Stretch(
    val from: String = "",
    val to: String = "",
    val days: Int = 0,
    val minutes: Int = 0,
    val answers: Int = 0,
    val correct: Int = 0,
    val words: Int = 0
) {
    /** Секунд на один ответ — тот самый показатель беглости. Ноль, если ответов не было. */
    val perAnswer: Int get() = if (answers > 0) minutes * 60 / answers else 0
    val accuracy: Int get() = if (answers > 0) correct * 100 / answers else 0
    val real: Boolean get() = days > 0 && answers > 0
}

/**
 * «Что я мог сказать тогда и что сегодня» — фраза из закрытого урока.
 *
 * Берётся самая длинная черногорская фраза урока: длина предложения — то
 * единственное, по чему человек со стороны мгновенно видит разницу, без
 * процентов и полосок.
 */
data class Milestone(
    val me: String,
    val ru: String,
    val day: String,
    val lesson: String
)

data class StatsState(
    val today: DayStatEntity = DayStatEntity(day = ""),
    val total: DayStatEntity = DayStatEntity(day = ""),
    val days: List<DayStatEntity> = emptyList(),
    val lessonsDone: Int = 0,
    val lessonsTotal: Int = 0,
    val exercisesDone: Int = 0,
    val exercisesTotal: Int = 0,
    val wordsIntroduced: Int = 0,
    val wordsLearned: Int = 0,
    val wordsTotal: Int = 0,
    val dueLessons: Int = 0,
    val dueWords: Int = 0,
    /** В скольких из тридцати дней вообще занимались. */
    val activeDays: Int = 0,
    /** Сколько дней подряд занимались сейчас и сколько подряд выходило лучше всего. */
    val streak: Int = 0,
    val bestStreak: Int = 0,
    /** День первого занятия — `2026-08-25`. Пустая строка, если занятий ещё не было. */
    val since: String = "",
    /** Дней занятий за всю историю, а не за тридцать дней графика. */
    val daysLearned: Int = 0,
    val storiesDone: Int = 0,
    val storiesTotal: Int = 0,
    /** Первые и последние дни занятий — для сравнения «было — стало». */
    val before: Stretch = Stretch(),
    val after: Stretch = Stretch(),
    /** Накопительный счёт заведённых слов по дням, для кривой роста. */
    val wordsCurve: List<Int> = emptyList(),
    val saidThen: Milestone? = null,
    val saidNow: Milestone? = null,
    /** Пройденные срезы, от старого к свежему. */
    val checkups: List<CheckupEntity> = emptyList(),
    val loading: Boolean = true
)

data class HomeState(
    val groups: List<LessonGroup> = emptyList(),
    val storyGroups: List<StoryGroup> = emptyList(),
    val dueCount: Int = 0,
    val vocab: VocabTracks = VocabTracks(),
    val daily: DailyPlan = DailyPlan(),
    val stats: StatsBrief = StatsBrief(),
    /** Свежий релиз, если он есть: строка появляется только тогда. */
    val update: Release? = null,
    val tab: HomeTab = HomeTab.Lessons,
    /** Заголовки развёрнутых разделов. По умолчанию свёрнуты все. */
    val expandedGroups: Set<String> = emptySet(),
    val loading: Boolean = true,
    val error: String? = null
)

/** Экран настроек: копия прогресса, отчёт о жалобах, проверка синтеза речи. */
data class SettingsState(
    val complaintCount: Int = 0,
    val filePath: String = "",
    val versionName: String = "",
    val versionCode: Int = 0,
    /** Папка для копии прогресса, если выбрана и право на неё живо. */
    val progressFolder: String? = null,
    /** Путь копии на самом телефоне — она пишется всегда. */
    val progressLocal: String = "",
    /** Когда и куда копия легла в последний раз. */
    val progressLastSave: String? = null,
    /** Есть ли на телефоне копия, из которой можно восстановиться. */
    val progressLocalExists: Boolean = false,
    /** Сколько минут в день назначено ежедневному заданию. */
    val dailyMinutes: Int = Pace.DEFAULT_MINUTES,
    /** Помнить ли ответы, засчитанные Claude. По умолчанию да. */
    val cacheEnabled: Boolean = true,
    /** Сколько жалоб ждёт отправки в GitHub. */
    val complaintsLeft: Int = 0,
    /** Почему очередь встала, если встала. */
    val complaintsError: String? = null,
    /** Настроен ли токен: без него отправлять нечем. */
    val issuesReady: Boolean = false,
    /** Сколько ответов уже запомнено. */
    val cacheCount: Int = 0,
    /** Вердиктов взято из памяти. */
    val cacheHits: Int = 0,
    /** Вердиктов спрошено у модели. */
    val cacheAsked: Int = 0,
    /** Пишутся ли задержки. По умолчанию нет: диагностика нужна не всегда. */
    val diagOn: Boolean = false,
    /** Сколько замеров накоплено в этом запуске. */
    val diagRecords: Int = 0,
    /** Что известно про свежий релиз: null — ещё не спрашивали. */
    val update: Release? = null,
    /** Что происходит с обновлением прямо сейчас — показывается строкой. */
    val updateState: String? = null,
    /** Когда настройки курса забирали в последний раз и чем это кончилось. */
    val tuningFetched: String? = null,
    /** Результат последнего действия — показывается под кнопками. */
    val notice: String? = null
)

data class SessionItem(
    val lessonId: String,
    val exercise: Exercise,
    /**
     * Повтор задания, отвеченного неверно, в конце урока (Катя, 14.10.2026;
     * заметка 278). Расписания и счёта урока не трогает: вердикт по заданию
     * вынесен первым ответом, а повтор — чтобы уйти из урока с верным.
     */
    val retry: Boolean = false
)

/** Строка раздела «Истории» на главном экране. */
data class StoryCard(
    val ref: StoryRef,
    val mode: StoryMode,
    val done: Int,
    val finished: Boolean
)

/**
 * Группа историй на вкладке «Истории» — по одной на занятие.
 *
 * Тексты в группах те же самые, разное — что с ними делают. Поэтому группа, а
 * не отдельный список историй: перевод «На рынке» и чтение «На рынке» — одна
 * история и два разных прогресса.
 */
data class StoryGroup(
    val mode: StoryMode,
    val cards: List<StoryCard>
) {
    val title: String get() = mode.title
    val done: Int get() = cards.count { it.finished }
}

/** Экран истории: где мы в тексте и сколько раз подряд не вышло. */
data class StoryState(
    val id: String,
    val title: String,
    /** Вводная истории по-русски — см. Story.intro. */
    val intro: String = "",
    val chunks: List<StoryChunk>,
    val mode: StoryMode = StoryMode.Read,
    val index: Int = 0,
    val attempts: Int = 0,
    /** Что расслышал движок на последней попытке — без этого непонятно, что не так. */
    val heard: String = "",
    /** Разбор последней попытки: «Совпало слов: 5 из 8» или замечание от модели. */
    val note: String = "",
    /**
     * Показан ли черногорский текст отрезка там, где он изначально закрыт.
     *
     * Появляется после нескольких неудач при переводе и на слух: дальше задача
     * уже не «переведи» и не «расслышь», а «произнеси», и проверяется она без
     * сети, как обычное чтение.
     */
    val revealed: Boolean = false,
    /** Ответ ушёл к модели и мы ждём вердикт. */
    val checking: Boolean = false,
    /**
     * Отрезок сдан, но следующий не начат: ждём кнопку «Продолжить».
     *
     * Бывает только на слух (1.91). До этого сданный отрезок сдвигал историю
     * сразу, и текст с переводом проявлялись ровно в те полсекунды, когда уже
     * звучала следующая фраза. Володя (issue 83): «мозг занят одновременно
     * прослушиванием новой фразы и чтением оригинала и перевода предыдущей…
     * это больше похоже на развитие многозадачности». Перевод у нас — награда
     * за сданный отрезок, и выдавать её в единственный момент, когда её нельзя
     * прочитать, значит не выдавать вовсе.
     */
    val passed: Boolean = false,
    /** Как зовут собеседника в диалоге. У обычной истории пусто. */
    val speaker: String = "",
    /**
     * Режим носителя: телефон в руках у приглашённого человека, он читает
     * историю вслух, а мы пишем голос (идея 99).
     *
     * Включается галочкой в настройках и действует только на чтение вслух.
     * Всё, что в этом режиме меняется, — следствие одного: **занимается не
     * ученик.** Проверять нечего (разбирать записи будем потом своими ушами),
     * засчитывать нечего (ни минуты, ни отрезки, ни серия дней), торопить
     * некого — следующая фраза ждёт нажатия.
     */
    val native: Boolean = false,
    /**
     * Номер захода по истории — меняется при «Пройти заново».
     *
     * Нужен режиму носителя: папка заводится на каждое прохождение, а
     * идентификатор истории при перечитывании не меняется — второй заход
     * лёг бы поверх первого. А перечитывать носитель будет: первый раз
     * всегда разминка.
     */
    val run: Int = 0,
    val glossaryMe: Map<String, String> = emptyMap()
) {
    val current: StoryChunk? get() = chunks.getOrNull(index)

    /** Текст, который в этом режиме надо произнести прямо сейчас. */
    val target: String get() = current?.sr.orEmpty()

    /** Диалог, а не сплошной текст: у отрезков размечены роли. */
    val dialog: Boolean get() = chunks.any { it.who.isNotBlank() }

    /**
     * Сейчас говорит собеседник, и отвечать не надо — надо понять.
     *
     * Только при переводе вслух. При чтении реплики собеседника читают наравне
     * со своими (это репетиция диалога целиком), на слух — повторяют за
     * голосом; разводить их там не на что. А вот перевод — единственный режим,
     * где роль меняет саму задачу: свою реплику надо сказать по-черногорски,
     * а чужую просто разобрать на слух.
     */
    val theirTurn: Boolean get() = mode == StoryMode.Translate && current?.theirs == true
}

/** Что показывает экран задания прямо сейчас. */
sealed interface Phase {
    data object Input : Phase
    data object Checking : Phase
    data class Result(
        val correct: Boolean,
        val feedback: String,
        val better: String,
        val expected: String,
        /** Ответ, на который вынесен вердикт — разбирая ошибку, надо видеть, что именно ты написал. */
        val answer: String
    ) : Phase
    data class Blocked(val message: String) : Phase

    /** Задание пропущено осознанно — не ошибка, показываем только правильный ответ. */
    data class Skipped(val expected: String) : Phase

    /**
     * Произнесённое не совпало, но попытки ещё есть.
     *
     * Отдельная фаза, а не сразу [Result]: движок распознавания ошибается сам
     * по себе — теряет предлоги, слышит соседнее слово, — и записывать это в
     * незнание нечестно. В историях отрезок повторяют, пока не выйдет, и в
     * уроке должно быть так же. Карточка SRS до последней попытки не трогается
     * вовсе: вердикт по заданию выносится один раз.
     */
    data class Retry(
        val attempts: Int,
        /** Что расслышал движок — иначе непонятно, что исправлять в следующий раз. */
        val heard: String,
        /** Сколько попыток осталось. Считает модель: константа у неё. */
        val left: Int
    ) : Phase
}

data class SessionState(
    val title: String,
    val note: String = "",
    val items: List<SessionItem>,
    val index: Int = 0,
    val phase: Phase = Phase.Input,
    val correct: Int = 0,
    val isReview: Boolean = false,
    /**
     * Тренировка вне расписания.
     *
     * Верный ответ в ней только прибавляется к счёту и не двигает интервал:
     * прогнать карточку десять раз за минуту не значит выучить слово. Ошибка
     * же считается полноценной — см. `Scheduler.practice`.
     */
    val practice: Boolean = false,
    /**
     * Очередь собрана не по расписанию.
     *
     * Так работают перевёртыши: они берут всё, что в обороте, — как виджет на
     * домашнем экране, — и среди взятого созревшего может не быть вовсе.
     * Правило отсюда ровно то же, которым виджет отмечает «вспомнил»
     * (`Scheduler.recalled`): **созревшая** карточка двигается обычным
     * ответом, **несозревшая** идёт как тренировка — счёт растёт, интервал
     * стоит. Без оговорки двадцать карточек за вечер уехали бы на полгода по
     * одному вечеру.
     *
     * От [practice] отличается тем, что долг всё же разбирается: карточка,
     * которую и так спросили бы сегодня, спрошена по-настоящему.
     */
    val offSchedule: Boolean = false,
    /**
     * Заход без конца (4.21, владелец: «сделать перевёртыши бесконечными —
     * не фиксированный урок, а просто бесконечное изучение слов»).
     *
     * Кончилась порция — [AppViewModel.next] добирает следующую тем же
     * правилом отбора, и так пока человек сам не выйдет. Конец занятия тогда —
     * это выход, а не последняя карточка: там и засчитывается занятие.
     */
    val endless: Boolean = false,
    /** Бесконечный заход форм, а не слов: из чего добирать порцию. */
    val flipForms: Boolean = false,
    /**
     * Собрано ежедневным заданием.
     *
     * Отличается от повторения тем, что может вводить новые уроки порциями, —
     * а значит на этой сессии урок может закончиться, и запись о нём надо
     * сделать (см. [AppViewModel.finish]).
     */
    val daily: Boolean = false,
    /**
     * Срез: измерение, а не занятие.
     *
     * Такая сессия **не трогает ничего** — ни интервалы, ни счёт дня, ни темп.
     * Это не экономия, а условие годности: прибор, который двигает то, что
     * измеряет, мерит собственный след. По той же причине у среза нет ни
     * подсказок по словам, ни второй попытки.
     */
    val checkup: Boolean = false,
    /**
     * Строгий тест раздела — перескок через раздел (`LessonRef.test`).
     *
     * Без подсказок, не больше [STRICT_MISTAKES] ошибок за попытку, и как
     * срез ничего не пишет в повторения: это проверка, а не занятие. Сдан —
     * все уроки до теста засчитываются пройденными.
     */
    val strict: Boolean = false,
    /** Ошибок в строгом тесте за эту попытку. */
    val mistakes: Int = 0,
    /** Строгий тест провален: ошибок больше [STRICT_MISTAKES]. */
    val failed: Boolean = false,
    /**
     * Когда показали текущее задание. По разнице со временем вердикта
     * замеряется темп — из него считается, сколько заданий влезает в
     * пятнадцать минут (`Pace`).
     */
    val shownAt: Long = 0L,
    /**
     * Время урока для заставки в конце — сумма того же списанного, что идёт
     * в отчёт занятий: простой дольше порога не считается. Заполняется в
     * момент `finished`, до того ноль.
     */
    val spentSeconds: Int = 0,
    val finished: Boolean = false,
    /** На текущее задание уже пожаловались — второй раз не предлагаем. */
    val complaintFiled: Boolean = false,
    /** Словарь подсказок по нажатию на слово; пустой — значит подсказок нет. */
    val glossary: Glossary = Glossary(),
    /**
     * Ошибки возвращаются в конец, пока не будут отвечены верно (урок,
     * открытый с вкладки; см. [SessionItem.retry]).
     */
    val retryWrong: Boolean = false
) {
    val current: Exercise get() = items[index].exercise
    /** Сколько заданий в уроке без повторов ошибок: из этого и считается счёт. */
    val firstTotal: Int get() = items.count { !it.retry }
    val progress: Float get() = if (items.isEmpty()) 0f else index.toFloat() / items.size
}

/**
 * Сколько карточек берём в одну сессию повторения.
 *
 * Число из головы, но не с потолка: при 11 заданиях в уроке два с небольшим
 * урока — это подход минут на пятнадцать. Остальное подождёт до следующего раза,
 * карточки никуда не денутся.
 */
// Значения приходят из config/tuning.json (см. data/Tuning.kt): имена
// и места использования те же, менять их теперь можно без пересборки.
private val REVIEW_LIMIT: Int get() = Config.current.srs.reviewLimit

/** Через сколько после прошлой проверки спрашивать про обновление снова, при возвращении. */
private const val UPDATE_RECHECK_MS = 60 * 60 * 1000L

/** Сколько ошибок прощает строгий тест раздела; следующая — провал (Катя). */
const val STRICT_MISTAKES = 3

/**
 * Потолок словарной сессии и дневная норма новых слов.
 *
 * Десять слов в день — то, на чём сходится практика (для начинающих 5–15), и
 * жёсткое правило при этом одно: сперва доделать сегодняшние повторения, потом
 * добавлять новое. Отсюда порядок сборки сессии: просроченное, потом новые
 * слова, потом открывшиеся карточки — и всё это под общим потолком.
 */
private val VOCAB_LIMIT: Int get() = Config.current.vocab.sessionLimit
private val NEW_WORDS_PER_DAY: Int get() = Config.current.vocab.newPerDay
private val POOL_TARGET: Int get() = Config.current.vocab.poolTarget

/**
 * Со скольких удачных повторений карточка считается усвоенной.
 *
 * По этому порогу открываются следующие: склонение — когда усвоено значение,
 * особая форма — когда усвоено склонение. Склонять слово, значения которого не
 * знаешь, упражнение ни о чём, а нагрузку такой порядок растягивает вдвое без
 * потери смысла.
 */
private val LEARNED_REPS: Int get() = Config.current.vocab.stepReps

/**
 * Экранов пар за заход на вкладке «Слова» в Катиной сборке (просьба Кати):
 * пять, разнесённых по заходу. В ежедневном задании — прежние
 * `vocab.matchScreens` из настроек.
 */
private const val TAB_MATCH_SCREENS = 5

/**
 * По скольку заданий вводить новый урок в ежедневном задании.
 *
 * Урок целиком — это одиннадцать заданий, то есть почти всё занятие, и это
 * блок: один материал подряд. Интерливинг (перемешивание похожих тем) на
 * отложенной проверке выигрывает у блоков, хотя во время самой тренировки
 * ощущается хуже — беглость ниже, ошибок больше. Порция в четыре задания
 * растягивает урок на два-три дня и оставляет место повторению и словам.
 */
private val LESSON_PORTION: Int get() = Config.current.daily.lessonPortion

/**
 * Уклон дня: чем сегодняшнее занятие отличается от вчерашнего.
 *
 * Заведён по словам владельца «сейчас скучновато». Скука была не ощущением, а
 * арифметикой: три четверти занятия уходили на повторение и словарь, а нового
 * было четыре задания, и так каждый день. Доли починили половину беды —
 * вторую половину чинит то, что дни перестали быть одинаковыми.
 *
 * Уклон **не отменяет** ни одного источника, а только меняет пропорции: долг
 * всё равно разбирается каждый день, просто в «день слов» ему достаётся
 * меньше. Иначе один пропущенный вид занятий копился бы неделями.
 *
 * Уклон виден на плашке, и это обязательное условие: незаметное разнообразие
 * ничем не отличается от его отсутствия.
 */
enum class DailyAccent(
    val title: String,
    val note: String,
    val lesson: Double,
    val review: Double,
    val word: Double,
    val story: Double,
    /** Речь вперёд: в повторении задания вслух идут первыми. */
    val spokenFirst: Boolean = false,
    /** Добавка к порции нового урока. */
    val portionBonus: Int = 0
) {
    New("НОВОЕ", "Сегодня больше нового материала", 1.8, 0.8, 0.8, 1.0, portionBonus = 4),
    Debt("ПОВТОРЕНИЕ", "Сегодня разбираем долги", 0.6, 1.6, 0.9, 0.8),
    Words("СЛОВА", "Сегодня упор на словарь", 0.8, 0.9, 1.8, 0.8),
    Aloud("ВСЛУХ", "Сегодня больше речи и чтения вслух", 0.9, 0.9, 0.8, 2.5, spokenFirst = true),
    Plain("ЗАНЯТИЕ", "Обычный день: всего понемногу", 1.0, 1.0, 1.0, 1.0);

    companion object {
        /**
         * Уклон дня. Считается от календарного дня, а не случайно: случайный
         * уклон нельзя ни предвидеть, ни пропустить сознательно, а «завтра
         * будет день речи» — это уже повод вернуться завтра.
         */
        fun of(day: java.time.LocalDate = java.time.LocalDate.now()): DailyAccent =
            entries[(day.toEpochDay().mod(entries.size))]
    }
}

/**
 * Как делится дневной бюджет между источниками.
 *
 * Доли, а не строгий приоритет. Строгий приоритет («сперва весь долг, потом
 * новое») правилен для одного словаря, но здесь источников четыре, и при
 * накопившемся долге повторение съедало бы день целиком месяцами: курс не
 * двигался бы вовсе. Доли гарантируют, что каждый день сдвигается всё
 * понемногу.
 *
 * Неизрасходованная доля не пропадает: она переливается следующему источнику
 * вторым проходом. Поэтому в день, когда повторять нечего, занятие всё равно
 * набирается полным.
 */
/**
 * Сколько просроченных карточек рассматривать при сборке.
 *
 * Не потолок занятия — потолок задаёт время. Это ограничение на выборку из
 * базы: в пятнадцать минут больше полусотни заданий не поместится никогда,
 * а разбирать ради этого весь накопившийся долг незачем.
 */
private val DAILY_POOL: Int get() = Config.current.daily.pool

/** Задания, где надо говорить или читать вслух. */
private val SPOKEN_TYPES = setOf("speaking", "repeat", "reading", "listening")

private val STORY_SHARE: Double get() = Config.current.daily.storyShare
private val LESSON_SHARE: Double get() = Config.current.daily.lessonShare
private val REVIEW_SHARE: Double get() = Config.current.daily.reviewShare
private val WORD_SHARE: Double get() = Config.current.daily.wordShare

/**
 * После скольких неудач подряд показываем черногорский текст отрезка.
 *
 * И при переводе, и на слух: вспомнить или расслышать с четвёртого раза уже не
 * выйдет, а упереться в отрезок насовсем — верный способ бросить историю.
 * Показанный текст превращает отрезок в чтение вслух: произнести-то его всё
 * равно надо.
 */
private val ATTEMPTS_BEFORE_REVEAL: Int get() = Config.current.story.attemptsBeforeReveal

/**
 * Сколько заходов даётся на задание, где отвечают голосом.
 *
 * Три — столько же, сколько в историях. Одного было мало: движок распознавания
 * теряет предлоги и слышит соседнее слово сам по себе, и с одной попытки
 * задание проваливалось не по знанию, а по везению. Больше трёх не нужно: если
 * не вышло трижды, дело уже не в движке.
 */
private val SPOKEN_ATTEMPTS: Int get() = Config.current.daily.spokenAttempts

/**
 * Сколько дней показывает график в отчёте.
 *
 * Тридцать — просьба владельца, и число разумное само по себе: месяц виден
 * целиком, а недельный ритм (выходные-будни) на нём уже читается.
 */
private const val STATS_DAYS = 30

/**
 * Сколько дней занятий берётся в каждую половину сравнения «было — стало».
 *
 * Семь — неделя работы, а не неделя календаря: за это время набирается
 * достаточно ответов, чтобы среднее не прыгало от одного удачного дня.
 */
private const val STRETCH_DAYS = 7

/** Сколько последних дней показывает кривая роста словаря. */
private const val CURVE_DAYS = 90

/**
 * Сколько слов спрашивает срез и на сколько полос делится словарь.
 *
 * Тридцать — это около семи минут, то есть половина занятия: срез, который
 * жалко начинать, не делают вовсе. Выборка **случайная и по полосам частоты**,
 * а не фиксированный список: фиксированный человек за три раза выучит наизусть
 * и будет мерить не язык, а память на сам тест. Полосы же срезают главную беду
 * случайной выборки — один раз попались десять простых слов, другой десять
 * редких, и числа скачут без всякой связи со знанием.
 *
 * Платой остаётся ошибка выборки: тридцать слов из 1152 дают разброс в
 * несколько процентов, и одна пара срезов ничего не доказывает. Доказывает
 * направление на трёх-четырёх.
 */
private const val CHECKUP_ITEMS = 30
private const val CHECKUP_BANDS = 3

/**
 * Секунды в минуты, округляя к ближайшей.
 *
 * Не в UI, потому что округление тут — часть того, что мы утверждаем:
 * «12 минут» из 11 минут 40 секунд честнее, чем «11». Отсекать хвост значило бы
 * систематически занижать каждую цифру отчёта.
 */
fun minutesOf(seconds: Int): Int = (seconds + 30) / 60

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LessonRepository(app)
    private val dao = AppDb.get(app).dao()
    private val checker = HaikuChecker()
    private val complaints = ComplaintStore(app)
    private val issues = GithubIssues()
    private val updater = Updater(app)

    /** Имя телефона для отчётов — считается один раз, читает системные настройки. */
    private val device: String by lazy { complaints.deviceTag() }

    /**
     * Чей это телефон. Не `by lazy`, в отличие от [device]: карта имён
     * приходит с настройками, а они догоняются фоном уже после запуска, и
     * запомненное однажды «не знаю» осталось бы таким до конца дня.
     */
    private val person: String? get() = complaints.person()

    /** Хвост хеша устройства — уходит в каждую строку журнала прохождений. */
    private val who: String by lazy { complaints.deviceId() }

    /**
     * Сколько скачано обновления, от нуля до единицы. `null` — не качаем.
     *
     * Своим потоком, а не полем в [HomeState]: главный экран пересобирается
     * целиком после каждого занятия и после прихода настроек, и доля,
     * положенная внутрь состояния, обнулялась бы посреди скачивания. Заодно
     * одно и то же число видно и на главном, и в настройках — нажать
     * «обновить» можно с обоих экранов.
     */
    // С 0.51 — поток службы скачивания: качается и при свёрнутом приложении.
    val download: StateFlow<Float?> = com.crnogorski.trener.work.UpdateWork.progress

    /** Контекст для того, что зовут из методов: `app` виден только в инициализации. */
    private val ctx: android.content.Context = app.applicationContext

    /**
     * Свежий релиз, если он есть.
     *
     * Живёт в модели, а не только в состоянии настроек: о нём должен знать и
     * главный экран, куда человек заходит каждый день, — в настройки же
     * заглядывают раз в месяц.
     */
    private var freshRelease: Release? = null
    private val progress = ProgressStore(app, dao)
    private val cache = VerdictCache(app)
    private val vocabRepo = VocabRepository(app)
    private val pace = Pace(app)

    /** Последний отправленный ответ — попадает в жалобу как есть. */
    private var lastAnswer: String = ""

    /**
     * Идёт ли проверка прямо сейчас.
     *
     * Раньше от повторной отправки защищала [Phase.Checking], которую ставили
     * сразу: экран с ней ввода не показывает. Теперь между отправкой и этой
     * фазой есть заглядывание в кэш, и на попадании фазы не будет вовсе —
     * значит нужен собственный засов, иначе один ответ можно отправить дважды.
     */
    private var checking = false

    /**
     * Состояние карточки до последней проверки: `exerciseId` и то, чем она была
     * (или null, если карточки ещё не существовало). Нужно, чтобы жалоба могла
     * откатить запись — см. [complain].
     */
    private var cardBeforeAnswer: Pair<String, CardEntity?>? = null

    private val _home = MutableStateFlow(HomeState())
    val home: StateFlow<HomeState> = _home.asStateFlow()

    /**
     * Вкладка и развёрнутые разделы живут не в HomeState, а рядом.
     *
     * HomeState пересобирается целиком после каждого урока, и то, что человек
     * открыл руками, схлопывалось бы у него на глазах при каждом возвращении.
     */
    // Приложение открывается на «Уроках» (Катя, 14.10.2026): курс с нуля, и
    // следующий урок — главное, что ученику нужно увидеть.
    private var tab: HomeTab = HomeTab.Lessons
    private var expanded: Set<String> = emptySet()

    /**
     * Раздел, который раскрыли сами, потому что в нём следующий урок. Помним,
     * чтобы раскрывать его один раз: свернул руками — остаётся свёрнутым, пока
     * следующий урок не переедет в другой раздел.
     */
    private var autoOpened: String? = null

    private val _session = MutableStateFlow<SessionState?>(null)
    val session: StateFlow<SessionState?> = _session.asStateFlow()

    private val _settings = MutableStateFlow<SettingsState?>(null)
    val settings: StateFlow<SettingsState?> = _settings.asStateFlow()

    private val _stats = MutableStateFlow<StatsState?>(null)
    val stats: StateFlow<StatsState?> = _stats.asStateFlow()

    /**
      * Открыт ли прогон корпуса.
      *
      * Флаг, а не состояние: сам прогон живёт в своём экране и переживать
      * уходы с него не должен — уйдя, его обрывают намеренно.
      */
    private val _corpus = MutableStateFlow(false)
    val corpus: StateFlow<Boolean> = _corpus.asStateFlow()

    private val _splash = MutableStateFlow<SplashState?>(null)
    val splash: StateFlow<SplashState?> = _splash.asStateFlow()

    private val _story = MutableStateFlow<StoryState?>(null)
    val story: StateFlow<StoryState?> = _story.asStateFlow()

    /**
     * Когда показали текущий отрезок истории.
     *
     * Отдельно от [SessionState.shownAt]: у историй свой экран и своё
     * состояние. Отсчёт сбрасывается на каждой попытке, а не только на удачной,
     * — неудачная попытка это тоже потраченная минута.
     */
    private var storyClock: Long = 0L

    /**
     * Календарный день, на который собран нынешний главный экран.
     *
     * Нужен ровно для одного: понять при возвращении в приложение, не
     * наступило ли назавтра. См. [refreshIfNewDay].
     */
    private var homeDay: String = ""

    /** Короткое подтверждение поверх любого экрана — показывается и гасится в MainActivity. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /**
     * Когда в последний раз спрашивали про обновление. Объявлено до `init`:
     * объявленное ниже обнулилось бы уже после первой проверки.
     */
    private var updateCheckedAt = 0L

    /**
     * Номер последней начатой сборки главного экрана — см. [refreshHome].
     * Объявлено до `init`: `init` зовёт `refreshHome`, и объявленное ниже было
     * бы ещё `null` — так падал запуск 0.56.
     */
    private val homeRun = java.util.concurrent.atomic.AtomicInteger()

    init {
        // Список нарисованных картинок — до первой сборки заданий, иначе первые
        // карточки за запуск вышли бы с эмодзи. Это assets.list и маленький
        // файл, миллисекунды.
        WordPicture.init(app)
        refreshHome()
        // Свежие настройки курса: пришли — применились сразу, не пришли —
        // работаем на вчерашних, и это не повод шуметь.
        viewModelScope.launch { Trace.span("сеть: настройки курса") { Config.refresh(app) } }
        // Ударения: файл маленький, читается один раз за запуск. Не прочитался
        // — метки останутся только у коротких слов, где их считает правило.
        viewModelScope.launch { Stress.load(app) }
        lookForUpdate()
        // Неотправленное с прошлого раза: сети могло не быть, когда жаловались.
        sendComplaints()
        // Отчёт диагностики за прошлые запуски — если он созрел. Пятым делом и
        // фоном: он про запуск, а не участник запуска.
        sendDiagnostics(auto = true)
        // Журнал прохождений — туда же и по тому же правилу: созрел, значит
        // уехал. Молчит, если писать нечего или токена нет.
        sendJournal()
        // Почему умер прошлый процесс. Спрашиваем систему, а не себя: своего
        // обработчика в умирающем процессе у нас нет и заводить его незачем.
        // Запрос идёт в фоне — это обращение к системной службе, и на пути к
        // первому кадру ему не место.
        viewModelScope.launch(Dispatchers.IO) { Trace.noteExits(ctx) }
        // Ответы на свои жалобы. Без этого починка приезжает молча: issue
        // человек не видит вовсе — репозиторий приватный, — и обратной связи
        // у него нет никакой. Запрос уходит, только если телефон помнит за
        // собой хоть одну незакрытую issue.
        viewModelScope.launch {
            Trace.span("сеть: ответы на жалобы") { Replies.check(ctx, issues) }
        }
        dropExcluded()
    }

    /**
     * Убрать карточки слов, выброшенных из курса (`Excluded`).
     *
     * Слово перестаёт существовать для приложения в `VocabRepository.load`, но
     * карточка, заведённая до этого, остаётся в базе: задания по ней больше не
     * построить, а в «просрочено» она считается — и счётчик на словарной
     * вкладке показывал бы долг, который нечем разобрать.
     *
     * Проход разовый по смыслу и дешёвый по делу: без выброшенных слов первый
     * же запрос вернёт пустой список, и дальше не происходит ничего. Своего
     * флага «уже чистили» поэтому нет — он был бы дороже самой проверки и
     * умел бы рассинхронизироваться с пополнением списка.
     */
    private fun dropExcluded() = viewModelScope.launch(Dispatchers.Default) {
        val doomed = dao.vocabCards(VocabRepository.LESSON_ID)
            .filter {
                VocabRepository.lemmaOf(it.exerciseId)
                    ?.let { lemma -> !Excluded.allows(lemma) } == true
            }
            .map { it.exerciseId }
        if (doomed.isNotEmpty()) dao.deleteCards(doomed)
    }

    /**
     * Пересобрать главный экран.
     *
     * **Считается в `Dispatchers.Default`, а не там, где запущено.**
     * `viewModelScope` по умолчанию — главный поток, и до 1.69 вся сборка шла
     * на нём: разбор словаря, отбор карточек, дележ бюджета. Диагностика с
     * телефона показала ровно это — «главный поток занят» до 5,8 секунды, то
     * есть приложение стояло колом, пока экран собирался.
     *
     * Состояние публикуется прямо отсюда, из фонового потока: `StateFlow`
     * этого не запрещает, а Compose сам перерисуется на своём.
     */
    fun refreshHome() {
        // Сборка идёт секунды, и две могут перекрыться. Публикует только
        // последняя начатая: иначе медленная холодная сборка со старым
        // оглавлением затирала экран, только что собранный под пришедший
        // пакет уроков, — «Новые уроки: …» всплывало, а уроков не было
        // (Катя, 07.12.2026, пакет 9: экран 9 с, пакет 3 с).
        val run = homeRun.incrementAndGet()
        viewModelScope.launch {
          Trace.span("главный экран целиком") {
           withContext(Dispatchers.Default) {
            try {
                val refs = repo.index().lessons
                // Первый запрос к базе за запуск — тут же открытие файла базы и
                // миграции, если версия сменилась.
                val byId = Trace.span("база: пройденные уроки") { dao.lessonProgress() }
                    .associateBy { it.lessonId }
                val cards = refs.mapIndexed { i, ref ->
                    val p = byId[ref.id]
                    val gate = refs.gateBefore(i, byId.keys)
                    LessonCard(
                        ref, p != null, p?.let { "${it.correct}/${it.total}" },
                        gate = gate,
                        jumpHere = gate != null && i > 0 && refs[i - 1].test
                    )
                }
                // Группируем подряд идущие, а не сортируем: порядок уроков задаёт
                // index.json, и раздел не должен его перетасовывать.
                val groups = buildList<LessonGroup> {
                    cards.forEach { card ->
                        val title = card.ref.section
                        val last = lastOrNull()
                        if (last != null && last.title == title) {
                            set(lastIndex, last.copy(cards = last.cards + card))
                        } else {
                            add(LessonGroup(title, listOf(card)))
                        }
                    }
                }
                // Текущий раздел — тот, где есть непройденный и незапертый урок
                // или тест, — раскрывается сам (Катя, 14.10.2026).
                groups.firstOrNull { g -> g.cards.any { !it.done && it.gate == null } }
                    ?.title?.takeIf { it.isNotBlank() && it != autoOpened }
                    ?.let { title ->
                        autoOpened = title
                        expanded = expanded + title
                    }
                val storyDone = Trace.span("база: прогресс историй") { dao.storyProgress() }
                    .associateBy { it.storyId to it.mode }
                val storyRefs = repo.stories().stories
                val state = HomeState(
                    tab = tab,
                    expandedGroups = expanded,
                    groups = groups,
                    // Один и тот же список историй в каждом занятии: прогресс
                    // у них разный, а тексты общие.
                    storyGroups = StoryMode.entries.map { mode ->
                        StoryGroup(
                            mode,
                            storyRefs.map { ref ->
                                val p = storyDone[ref.id to mode.key]
                                StoryCard(
                                    ref, mode,
                                    p?.chunksDone ?: 0,
                                    (p?.finishedAt ?: 0L) > 0L
                                )
                            }
                        )
                    },
                    dueCount = Trace.span("база: сколько просрочено") {
                        dao.dueCount(System.currentTimeMillis(), VocabRepository.LESSON_ID)
                    },
                    // Сводка словаря тут не считается вовсе: она тянет за собой
                    // разбор 407 КБ, а это 2,5–4,6 секунды на телефоне владельца
                    // — и всё это до первого кадра. Берём прошлую и обновляем
                    // вторым проходом; на вкладке «Слова» числа догонят сами.
                    vocab = _home.value.vocab,
                    stats = Trace.span("база: сводка за день") { statsBrief() },
                    update = freshRelease,
                    daily = Trace.span("сборка ежедневного задания") { buildDaily() },
                    loading = false
                )
                // Проверка у самой публикации, а не раньше: ежедневное задание
                // собирается внутри HomeState, и это самая долгая часть.
                if (run != homeRun.get()) return@withContext
                homeDay = LocalDate.now().toString()
                _home.value = state
            } catch (e: Exception) {
                if (run != homeRun.get()) return@withContext
                _home.value = HomeState(loading = false, error = e.message ?: "Не удалось прочитать уроки")
            }
           }
          }
          refreshVocabSummary()
        }
    }

    /**
     * Вернулись в приложение — пересобрать экран, если наступил новый день.
     *
     * Заведено по жалобе Володи (issue 64): «сегодня первый раз открыл
     * приложение, а оно показывает, что сегодня уже сделано 4 задания на
     * 8 минут». Приложение не соврало дважды — оно соврало один раз, словом
     * «сегодня»: числа были вчерашние.
     *
     * Причина не в статистике, а в том, когда пересобирается экран.
     * [refreshHome] зовётся при **создании** модели и после занятий, а входа
     * обратно в приложение не слушал никто. Android же, когда нажимают
     * «домой», процесс обычно не убивает: назавтра иконка возвращает ту же
     * Activity с той же моделью, `init` не случается, и на экране остаётся
     * вчерашний вечер.
     *
     * Устаревает при этом не одна строка статистики, а весь [HomeState] —
     * план на сегодня, счётчик повторения, серия дней, уклон дня. Но врёт
     * только надпись «Сегодня»: остальное просто несвежее, а это разные беды.
     *
     * **Проверяется именно день, а не «вернулись вообще».** Пересобирать на
     * каждый возврат было бы правильнее всего, если бы это ничего не стоило,
     * но [refreshHome] — самая тяжёлая работа в приложении (по диагностике с
     * телефона 0,4–1,5 секунды даже после переноса в фоновый поток), и платить
     * её за каждое переключение из мессенджера незачем: за минуту в чужом
     * приложении на главном экране не меняется ничего.
     */
    fun refreshIfNewDay() {
        if (homeDay.isNotEmpty() && homeDay != LocalDate.now().toString()) refreshHome()
        // Обновление спрашивается и при возвращении, если с прошлого раза
        // прошёл час (заметка 283). Раз за запуск было мало: Android держит
        // процесс сутками, и до нового запуска свежая сборка не находилась.
        if (System.currentTimeMillis() - updateCheckedAt > UPDATE_RECHECK_MS) lookForUpdate()
    }


    /**
     * Сводка словаря — вторым проходом, после того как экран уже показан.
     *
     * Она нужна одной вкладке из четырёх, а стоит разбора всего словарного
     * файла. Ждать её до первого кадра значило бы платить четыре секунды за
     * числа, на которые человек в этот заход может и не взглянуть.
     */
    private fun refreshVocabSummary() {
        viewModelScope.launch {
            val tracks = Trace.span("словарь: сводка") {
                withContext(Dispatchers.Default) { vocabSummary() }
            }
            _home.value = _home.value.copy(vocab = tracks)
        }
    }

    fun selectTab(next: HomeTab) {
        tab = next
        _home.value = _home.value.copy(tab = next)
    }

    fun toggleGroup(title: String) {
        expanded = if (title in expanded) expanded - title else expanded + title
        _home.value = _home.value.copy(expandedGroups = expanded)
    }

    // --- Ежедневное задание ---

    /**
     * Кандидат в занятие: задание и во сколько секунд оно оценено.
     *
     * Оценка нужна до того, как задание показано: набор режется по времени,
     * а не по числу упражнений.
     */
    private class Cand(val item: SessionItem, val seconds: Double)

    /**
     * Ежедневное задание: что делать сегодня, если открыть и не выбирать.
     *
     * Ничего не записывает: плашка на главном пересобирается после каждого
     * занятия, и если бы сборка отмечала взятые слова, дневная норма выгорала
     * бы от одного разглядывания экрана. Отмечает [startDaily], по готовому
     * набору.
     *
     * [extra] — «ещё столько же»: бюджет считается от нуля, а не от остатка.
     * Запрещать заниматься сверх нормы незачем, но и молча продолжать после
     * пятнадцати минут неправильно — это уже другое решение, и принимает его
     * человек.
     */
    private suspend fun buildDaily(extra: Boolean = false): DailyPlan =
      withContext(Dispatchers.Default) {
        val minutes = pace.minutes
        val spent = (pace.spentToday() + 30) / 60
        val plan = DailyPlan(minutes = minutes, spent = spent, left = pace.leftToday())
        val budget = (if (extra) minutes * 60 else pace.leftToday()).toDouble()
        if (budget <= 0.0) return@withContext plan

        val accent = DailyAccent.of()
        val now = System.currentTimeMillis()
        // Без сети свободные переводы не проверить. Не блокируем всё занятие,
        // как это делает урок, а просто не берём их: ежедневное задание должно
        // собираться в метро.
        val online = Trace.span("сеть: есть ли связь") { isOnline() }
        fun ok(ex: Exercise) = online || !ex.needsModelCheck

        // --- кандидаты ---
        val portion = Trace.span("подбор: следующая порция урока") { nextPortion() }
        val lessonCands = portion?.second.orEmpty().filter(::ok).map {
            Cand(SessionItem(portion!!.first.id, it), pace.seconds(it.typeName))
        }

        val due = Trace.span("база: просроченные карточки") {
            dao.dueCards(now, DAILY_POOL, VocabRepository.LESSON_ID)
        }
        val known = repo.exercisesIn(due.map { it.lessonId })
        val spreadReview = spread(
            due.mapNotNull { card ->
                known[card.exerciseId]
                    ?.takeIf { ok(it.second) }
                    ?.let { (lesson, ex) ->
                        Cand(SessionItem(lesson, ex), pace.seconds(ex.typeName))
                    }
            }
        ) { it.item.lessonId }
        // В день речи задания вслух идут первыми — но только внутри повторения:
        // порядок заданий урока трогать нельзя, они опираются друг на друга.
        val reviewCands = if (!accent.spokenFirst) spreadReview else {
            val (spoken, rest) = spreadReview.partition { it.item.exercise.typeName in SPOKEN_TYPES }
            spoken + rest
        }

        val wordCands = Trace.span("подбор: слова на сегодня") { dailyWords(now) }

        // --- дележ бюджета ---
        //
        // Первый проход — каждому источнику своя доля, второй — остаток
        // переливается тем, у кого материал ещё есть. Порядок второго прохода
        // не тот же, что первого: лишнее время лучше отдать долгу и словам,
        // чем вывалить сверх нормы ещё кусок нового урока.
        // Катина сборка: истории в ежедневное задание не входят вовсе (решение
        // Кати) — они уровня основного курса, а её ученик идёт от нуля. На
        // своей вкладке они остаются, читать можно по желанию.
        val storyBudget = 0.0
        val body = budget - storyBudget
        val lists = listOf(lessonCands, reviewCands, wordCands)
        val caps = listOf(
            body * LESSON_SHARE * accent.lesson,
            body * REVIEW_SHARE * accent.review,
            body * WORD_SHARE * accent.word
        )
        val cursor = IntArray(3)
        val picked = List(3) { mutableListOf<Cand>() }
        var used = 0.0

        fun drain(i: Int, cap: Double, count: Int = Int.MAX_VALUE) {
            var own = picked[i].sumOf { it.seconds }
            while (cursor[i] < lists[i].size && picked[i].size < count) {
                val cand = lists[i][cursor[i]]
                if (own + cand.seconds > cap || used + cand.seconds > body) break
                cursor[i]++
                own += cand.seconds
                used += cand.seconds
                picked[i] += cand
            }
        }

        // Первый проход: каждому своя доля, урок — ещё и порцией по числу
        // заданий, иначе доля времени пустила бы в занятие сразу весь урок.
        drain(0, caps[0], LESSON_PORTION + accent.portionBonus)
        drain(1, caps[1])
        drain(2, caps[2])

        // Второй проход: остаток тем, у кого материал ещё есть. Порядок другой
        // — лишнее время лучше отдать долгу и словам, чем вывалить сверх нормы
        // ещё кусок нового урока.
        //
        // Ограничение порции тут снимается, и это не оплошность. В начале курса
        // повторять нечего, а дневная норма слов — десять; без этого прохода
        // первое занятие вышло бы трёхминутным при заказанных пятнадцати. Когда
        // повторению и словам есть чем занять время, до урока остаток не
        // доходит, и порция работает как задумано.
        drain(1, body)
        drain(2, body)
        drain(0, body)

        // --- порядок показа ---
        //
        // Новый материал идёт первым и подряд: задания урока опираются друг на
        // друга — сперва объясняют правило, потом его спрашивают, — и
        // перемешивать их между собой значит спрашивать раньше объяснения.
        // Всё остальное чередуется по кругу: повторение, слово, повторение,
        // слово. Это и есть интерливинг, ради которого затевалось.
        val items = picked[0].map { it.item }.toMutableList()
        var a = 0
        var b = 0
        while (a < picked[1].size || b < picked[2].size) {
            if (a < picked[1].size) items += picked[1][a++].item
            if (b < picked[2].size) items += picked[2][b++].item
        }

        // Истории — хвостом, отдельным шагом. Если упражнений не набралось
        // вовсе, весь бюджет уходит им: занятие всё равно должно состояться.
        // В Катиной сборке историй в ежедневном нет — даже когда упражнений не
        // набралось: пустой день честнее сказки для того, кто знает десять слов.
        val story = null

        return@withContext plan.copy(
            items = items,
            review = picked[1].size,
            words = picked[2].size,
            lesson = picked[0].size,
            lessonTitle = portion?.first?.title.orEmpty(),
            accent = accent,
            story = story,
            // Только упражнения: у истории свой шаг и свой счёт отрезков.
            estimate = if (items.isEmpty()) 0 else (used / 60 + 0.5).toInt().coerceAtLeast(1)
        )
      }

    /**
     * Следующая порция нового урока — первые несколько заданий первого урока,
     * который ещё не заведён целиком.
     *
     * Пройденные насквозь уроки отсеиваются по записи в `lesson_progress` — без
     * неё пришлось бы спрашивать карточки каждого урока курса при каждой
     * пересборке главного экрана.
     */
    private suspend fun nextPortion(): Pair<LessonRef, List<Exercise>>? {
        val finished = dao.lessonProgress().mapTo(mutableSetOf()) { it.lessonId }
        for (ref in repo.index().lessons) {
            if (ref.id in finished) continue
            val have = dao.cardsIn(ref.id).mapTo(mutableSetOf()) { it.exerciseId }
            val fresh = repo.lesson(ref.id).exercises.filter { it.id !in have }
            // Отдаём урок целиком, а не порцией: порцию отрежет дележ бюджета.
            // Здесь она была бы потолком, из-за которого в пустой день занятие
            // не набралось бы.
            if (fresh.isNotEmpty()) return ref to fresh
            // Непройденный тест раздела — стена: за ним следующий раздел, и
            // начинать его, пока тест не закрыт, нельзя (Катя).
            if (ref.test) return null
        }
        return null
    }

    /**
     * Словарные кандидаты: сперва просроченное, потом открывшееся и новое.
     *
     * Оба направления вперемешку и в одной очереди: назвать слово и узнать
     * слово — разное знание, но время у них общее, и делить его пополам
     * искусственно незачем.
     */
    private suspend fun dailyWords(now: Long): List<Cand> {
        val file = vocabRepo.load()
        if (file.words.isEmpty()) return emptyList()
        val all = dao.vocabCards(VocabRepository.LESSON_ID)
        val byId = all.associateBy { it.exerciseId }
        val words = file.words.associateBy { it.id }

        val due = mutableListOf<SessionItem>()
        val ripe = all.filter { it.dueAt <= now }.sortedBy { it.dueAt }
        val forms = formsFor(ripe, words)
        ripe.forEach { card ->
            vocabExercise(file, words, forms, card.exerciseId, card.repetitions)?.let {
                due += SessionItem(VocabRepository.LESSON_ID, it)
            }
        }

        val fresh = mutableListOf<SessionItem>()
        addFreshVocab(file, byId, fresh, back = false)
        addFreshVocab(file, byId, fresh, back = true)

        // Экраны пар — первыми кандидатами: дележ бюджета берёт список по
        // порядку, и знакомство должно попадать в занятие раньше, чем набор
        // тех же слов.
        val matches = matchScreens(words, byId, fresh + due, all, now)
            .map { SessionItem(VocabRepository.LESSON_ID, it) }

        // **Несколько новых слов идут вперёд долга**, и это не вкусовщина, а
        // починка по замеру (копия прогресса, 12.09.2026). До 1.75 порядок был
        // «всё просроченное, потом новое», и новое не наступало никогда:
        // словарю достаётся 174 секунды занятия, из них 80 съедают два экрана
        // пар, на карточки остаётся семь штук в день — а созревает их около
        // двадцати. Очередь долга не кончается, и за две недели в словаре
        // завелось тридцать слов из тысячи ста пятидесяти двух.
        //
        // Долг от этого растёт быстрее — каждое новое слово это ещё две
        // карточки в обороте, — и это осознанная плата. Словарь, в который не
        // входят новые слова, это не словарь, а список из тридцати позиций.
        // **Карточки значения в ежедневном — перевёртышами** (4.21, владелец:
        // «в ежедневные задания то же самое можно включать, но с лимитом»).
        // Лимит тут и так есть — бюджет минут; меняется только способ
        // ответа. Карточка та же (`-mean`), так что расписание не замечает
        // разницы, а дележ бюджета считает их по своему темпу (`card`, семь
        // секунд против тринадцати у набора) — в те же минуты входит больше
        // слов. Остальные ступени — падежи, особые формы, обратный перевод —
        // остаются как были.
        fun voiced(item: SessionItem): SessionItem {
            val ex = item.exercise as? Exercise.Word ?: return item
            if (ex.native || !isMeaning(ex.id)) return item
            val word = words[VocabRepository.lemmaOf(ex.id) ?: return item] ?: return item
            return SessionItem(item.lessonId, file.flipFor(word))
        }

        val lead = Config.current.daily.freshLead
        return (matches + (fresh.take(lead) + due + fresh.drop(lead)).map(::voiced))
            .map { Cand(it, pace.seconds(it.exercise.typeName)) }
    }

    /**
     * Какую историю читать сегодня и сколько отрезков.
     *
     * Начатое вперёд недочитанного: возвращаться к брошенной истории через
     * неделю значит перечитывать её с начала. Перевод вслух без сети не
     * проверить, поэтому офлайн это занятие не предлагается.
     */
    private suspend fun nextStory(seconds: Double, online: Boolean): StoryStep? {
        val chunks = (seconds / pace.seconds("story")).toInt()
        if (chunks < 1) return null
        val refs = repo.stories().stories
        if (refs.isEmpty()) return null
        val done = dao.storyProgress().associateBy { it.storyId to it.mode }

        // Нетронутые вперёд начатых, а не наоборот, — и это перевёрнутое
        // правило. Ежедневное задание открывает историю **с первой фразы**
        // (см. openStory), поэтому предлагать начатую значит предлагать
        // перечитать то же начало; а нетронутая — это каждый день новый текст.
        // Дочитывают истории до конца с вкладки «Истории», там продолжение с
        // места работает по-прежнему.
        var fresh: StoryStep? = null
        var started: StoryStep? = null
        for (ref in refs) {
            for (mode in StoryMode.entries) {
                if (mode == StoryMode.Translate && !online) continue
                val p = done[ref.id to mode.key]
                val left = ref.chunks - (p?.chunksDone ?: 0)
                if (left <= 0) continue
                val step = StoryStep(ref.id, ref.title, mode, minOf(chunks, left), left)
                if (p == null && fresh == null) fresh = step
                if (p != null && started == null) started = step
            }
        }
        return fresh ?: started
    }

    /** Запуск ежедневного задания. [extra] — ещё один заход сверх нормы. */
    fun startDaily(extra: Boolean = false) {
        viewModelScope.launch {
            val plan = buildDaily(extra = extra)
            if (plan.items.isEmpty()) {
                _home.value = _home.value.copy(daily = plan)
                return@launch
            }
            // Норма новых слов отмечается тем, что реально попало в занятие,
            // а не тем, что попало в кандидаты: остальное обрезал бюджет.
            val cards = dao.vocabCards(VocabRepository.LESSON_ID).associateBy { it.exerciseId }
            vocabRepo.noteIntroduced(freshWords(plan.items, cards))

            _session.value = SessionState(
                title = "Сегодня",
                note = dailyNote(plan),
                items = plan.items,
                // Как повторение: записи о прохождении урока делает не конец
                // сессии, а закрытая порция — см. finish.
                isReview = true,
                daily = true,
                shownAt = System.currentTimeMillis(),
                glossary = repo.glossary()
            )
            guardNetwork(plan.items)
        }
    }

    private fun dailyNote(plan: DailyPlan): String = buildList {
        if (plan.lesson > 0) add("новое из «${plan.lessonTitle}» — ${plan.lesson}")
        if (plan.review > 0) add("повторение — ${plan.review}")
        if (plan.words > 0) add("слова — ${plan.words}")
    }.joinToString(", ").replaceFirstChar { it.uppercase() }

    /** Настройка длины занятия. */
    fun setDailyMinutes(value: Int) {
        pace.minutes = value
        refreshHome()
        _settings.value = _settings.value?.copy(dailyMinutes = pace.minutes)
    }

    /**
     * Строгий тест раздела — «Перейти сюда» у первого урока запертого раздела.
     *
     * Подсказок нет вовсе (пустой словарь подсказок, `Choice.hint` скрыт на
     * экране), ошибок не больше [STRICT_MISTAKES], в повторения не пишется
     * ничего. Сдан — все уроки до теста включительно засчитываются
     * ([finish]): так решила Катя — кто сдал тест раздела, тот знает и всё
     * до него.
     */
    fun startGate(testId: String) {
        viewModelScope.launch {
            val lesson = repo.lesson(testId)
            val items = lesson.exercises.map { SessionItem(testId, it) }
            _session.value = SessionState(
                title = lesson.title,
                note = "Без подсказок. Можно ошибиться не больше $STRICT_MISTAKES раз.",
                items = items,
                strict = true,
                shownAt = System.currentTimeMillis(),
                glossary = Glossary()
            )
            guardNetwork(items)
        }
    }

    fun startLesson(lessonId: String) {
        viewModelScope.launch {
            val lesson = repo.lesson(lessonId)
            val items = lesson.exercises.map { SessionItem(lessonId, it) }
            _session.value = SessionState(
                title = lesson.title,
                note = lesson.note,
                items = items,
                shownAt = System.currentTimeMillis(),
                glossary = repo.glossary(),
                retryWrong = true
            )
            guardNetwork(items)
        }
    }

    private suspend fun vocabSummary(): VocabTracks {
        val file = vocabRepo.load()
        if (file.words.isEmpty()) return VocabTracks()
        val now = System.currentTimeMillis()
        val cards = dao.vocabCards(VocabRepository.LESSON_ID)
        val words = file.words.size

        // Один проход вместо десяти. Раньше каждая цифра считалась своим
        // `count`, а `isBackCard` разбирает строку идентификатора — на двух
        // с половиной тысячах карточек это десяток полных обходов с разбором
        // строк на каждом. Считаем всё разом.
        var backDue = 0; var backReady = 0; var backLearned = 0; var backTotal = 0
        var frontDue = 0; var frontReady = 0; var frontLearned = 0
        var started = 0
        for (card in cards) {
            val back = isBackCard(card.exerciseId)
            val due = card.dueAt <= now
            val learned = card.correct >= VocabRepository.LEARNED
            // Отложенное рукой не идёт в счёт кнопки «Тренировать»: сам заход
            // его не берёт, и число на кнопке обещало бы больше, чем даёт.
            val hidden = Scheduler.snoozed(card, now)
            if (back) {
                backTotal++
                if (due) backDue++
                if (learned) backLearned++ else if (!hidden) backReady++
            } else {
                if (due) frontDue++
                if (learned) frontLearned++ else if (!hidden) frontReady++
                if (isMeaning(card.exerciseId)) started++
            }
        }

        fun track(back: Boolean, fresh: Int) = VocabTrack(
            due = if (back) backDue else frontDue,
            fresh = fresh,
            // Тренировать можно всё, что заведено и ещё не выучено, —
            // расписание тут не указ, на то она и тренировка. Кроме
            // отложенного рукой: «не нужно сейчас» сильнее расписания.
            ready = if (back) backReady else frontReady,
            learned = if (back) backLearned else frontLearned,
            started = if (back) backTotal else started,
            total = words
        )

        saveWidgetWords(file, cards)

        val budget = (NEW_WORDS_PER_DAY - vocabRepo.introducedToday()).coerceAtLeast(0)
        return VocabTracks(
            toTarget = track(back = false, fresh = minOf(budget, words - started)),
            // Обратный перевод своей дневной нормы не имеет: слово в него
            // попадает не «новым», а уже заведённым — назвать его надо было
            // раньше, чем узнать.
            toNative = track(back = true, fresh = started - backTotal)
        )
    }

    /**
     * Сложить список слов для виджета на домашнем экране (идея 143).
     *
     * Стоит здесь, а не в самом виджете, и это главное решение всей затеи:
     * словарь тут уже прочитан и разобран, а в виджете его разбор стоил бы
     * полутора-восьми секунд каждые полчаса — ровно то, от чего избавлялись в
     * 1.97. Виджету достаётся строка из настроек, см. [WidgetWords].
     *
     * **Слова — те, что в обороте**: заведённые и ещё не выученные, от самого
     * шаткого к более твёрдому (тот же счёт, что у тренировки вне расписания).
     *
     * **Отложенное рукой исключается.** «Уйти из глаз» значит отовсюду — это
     * уже стоило починки в 3.9, когда отложенное слово возвращалось в
     * тренировке и в парах через двадцать минут. Виджет самое видное место в
     * телефоне, и мелькать там отложенному нельзя тем более.
     *
     * **Хвост добирается частотными словами без карточек.** На свежей
     * установке в обороте нет ничего, и виджет остался бы пустым; а
     * предварительное знакомство со словом до первого спроса — то самое, ради
     * чего в 1.38 появился экран пар. Показать слово раньше, чем спросить, —
     * не изъян, а порядок.
     */
    private suspend fun saveWidgetWords(file: VocabFile, cards: List<CardEntity>) {
        val now = System.currentTimeMillis()
        val inPlay = cards.asSequence()
            .filter { isMeaning(it.exerciseId) && it.correct < VocabRepository.LEARNED }
            .filter { !Scheduler.snoozed(it, now) }
            .sortedBy { it.correct - 2 * it.lapses }
            .mapNotNull { VocabRepository.lemmaOf(it.exerciseId) }
            .distinct()
            .toList()
        // Хвост добирается словами, у которых **нет ни одной карточки**, а не
        // теми, кого нет в обороте. Это разные множества, и разница была
        // ошибкой (4.14, жалоба владельца): выученное и отложенное из оборота
        // выпадает, а раз карточка у него есть, вторым заходом оно
        // возвращалось в тот же список — отмеченное «уже знаю» приходило
        // обратно в тот же день, а хвост навсегда застревал на одних и тех же
        // частотных словах, потому что отметка его состав не меняла.
        val carded = cards.mapNotNullTo(mutableSetOf()) {
            VocabRepository.lemmaOf(it.exerciseId)
        }
        val order = inPlay.asSequence() + file.words.asSequence()
            .map { it.id }
            .filter { it !in carded }
        val glosses = file.words.associate { it.id to it.gloss }

        // Ударения нужны прямо здесь: в записи уезжает номер ударной буквы, а
        // не лемма, по которой его потом искать. Второй раз файл не читается.
        Stress.load(getApplication())

        WidgetWords.save(
            getApplication<Application>(),
            order.mapNotNull { lemma ->
                val gloss = WidgetWords.short(glosses[lemma].orEmpty())
                if (gloss.isEmpty()) return@mapNotNull null
                // Показывается иекавское написание, и ударение считается по
                // нему же: у «ovde» и «ovdje» ударная буква на разных местах.
                val shown = Ijekavica.show(lemma)
                WidgetWord(
                    word = shown,
                    gloss = gloss,
                    stress = Stress.of(shown) ?: -1,
                    emoji = WordEmoji.of(lemma).orEmpty(),
                    lemma = lemma,
                    picture = WordPicture.of(lemma).orEmpty()
                )
            }.take(WidgetWords.LIMIT).toList()
        )
        // Слово не сдвигаем: перелистывать карточку за человека при каждом
        // возвращении на главный экран незачем. Перерисовка нужна ради
        // другого — слово, только что отвеченное в занятии, из оборота ушло.
        WordWidget.redraw(getApplication<Application>())
        FlipWidget.redraw(getApplication<Application>())
    }

    /**
     * Прибавить сегодняшнему дню.
     *
     * Все слагаемые перечислены явно, хотя у запроса есть значения по
     * умолчанию: подставлять их через синтетический мост Kotlin в
     * сгенерированный Room код — лишний риск ради экономии строк.
     */
    private suspend fun bump(
        lessonSeconds: Int = 0,
        reviewSeconds: Int = 0,
        wordSeconds: Int = 0,
        storySeconds: Int = 0,
        answers: Int = 0,
        correct: Int = 0,
        lessons: Int = 0,
        sessions: Int = 0,
        chunks: Int = 0,
        words: Int = 0
    ) {
        dao.bumpDay(
            day = LocalDate.now().toString(),
            lessonSeconds = lessonSeconds,
            reviewSeconds = reviewSeconds,
            wordSeconds = wordSeconds,
            storySeconds = storySeconds,
            answers = answers,
            correct = correct,
            lessons = lessons,
            sessions = sessions,
            chunks = chunks,
            words = words
        )
    }

    /**
     * Время одного задания — в ту корзину, к которой оно относится.
     *
     * Вид занятия определяется не по сессии, а по самому заданию, и это
     * важнее, чем кажется: ежедневное задание перемешивает урок, повторение и
     * слова в одном заходе, и «время сессии» не сказало бы ничего. Словарь
     * виден по `lessonId`, а новый материал от повторения отличает наличие
     * карточки: её у задания ещё не было — значит его видят впервые.
     *
     * [correct] в `null` означает пропуск: время потрачено, ответа не было.
     */
    private suspend fun noteAnswer(
        item: SessionItem,
        existing: CardEntity?,
        seconds: Int,
        correct: Boolean?
    ) {
        val vocab = item.lessonId == VocabRepository.LESSON_ID
        val fresh = existing == null
        // Журнал прохождений: что запускали, на какой сборке и чем кончилось.
        // Пишется здесь же, где статистика дня, — это ровно та точка, где
        // задание считается пройденным, и второй такой не будет.
        Journal.note(
            ctx,
            unit = if (vocab) Journal.VOCAB else item.lessonId,
            kind = item.exercise.typeName,
            ok = correct,
            who = who
        )
        bump(
            lessonSeconds = if (!vocab && fresh) seconds else 0,
            reviewSeconds = if (!vocab && !fresh) seconds else 0,
            wordSeconds = if (vocab) seconds else 0,
            answers = if (correct == null) 0 else 1,
            correct = if (correct == true) 1 else 0
        )
    }

    /** Сложить отрезок дней в одну строку сравнения. */
    private fun stretch(days: List<DayStatEntity>): Stretch {
        if (days.isEmpty()) return Stretch()
        return Stretch(
            from = days.first().day,
            to = days.last().day,
            days = days.size,
            minutes = minutesOf(days.sumOf { it.seconds }),
            answers = days.sumOf { it.answers },
            correct = days.sumOf { it.correct },
            words = days.sumOf { it.words }
        )
    }

    /**
     * Показательная фраза закрытого урока.
     *
     * Годятся только задания, где черногорская сторона — целая фраза: перевод
     * на черногорский, сборка из слов и обе речевые. У `me_to_ru` черногорского
     * ответа нет вовсе, а `form` спрашивает одно слово — ни то, ни другое на
     * витрине ничего не показывает.
     */
    private suspend fun milestone(lesson: LessonProgressEntity?): Milestone? {
        if (lesson == null) return null
        val best = repo.lesson(lesson.lessonId).exercises.mapNotNull {
            when (it) {
                is Exercise.Speaking -> it.phrase to it.translation
                is Exercise.Repeat -> it.phrase to it.translation
                is Exercise.TranslateToTarget -> it.reference to it.prompt
                is Exercise.WordBank -> it.answer to it.prompt
                else -> null
            }
        }.maxByOrNull { it.first.split(' ').size } ?: return null
        return Milestone(
            me = best.first,
            ru = best.second,
            day = Instant.ofEpochMilli(lesson.completedAt)
                .atZone(ZoneId.systemDefault()).toLocalDate().toString(),
            lesson = lesson.lessonId
        )
    }

    /** Строка под заголовком главного экрана. */
    private suspend fun statsBrief(): StatsBrief {
        val rows = dao.days()
        val today = rows.firstOrNull { it.day == LocalDate.now().toString() }
        return StatsBrief(
            todayMinutes = minutesOf(today?.seconds ?: 0),
            todayAnswers = today?.answers ?: 0,
            totalMinutes = minutesOf(rows.sumOf { it.seconds }),
            totalSessions = rows.sumOf { it.sessions },
            streak = streakNow(rows)
        )
    }

    /**
     * Серия: сколько дней подряд занимались, считая назад от сегодня.
     *
     * **Сегодняшний пропуск серию ещё не рвёт.** Если последним днём занятий
     * было вчера, счёт продолжается: день не кончился, и объявлять серию
     * прерванной в полдень значило бы врать. Порвётся она сама, когда вчера
     * станет позавчера.
     *
     * Днём занятий считается любой день, где хоть что-то было (см.
     * [DayStatEntity.active]), а не только день с минутами: у восстановленных
     * задним числом уроков времени нет вовсе.
     */
    private fun streakNow(rows: List<DayStatEntity>): Int {
        val active = rows.filter { it.active }.mapTo(mutableSetOf()) { it.day }
        if (active.isEmpty()) return 0
        val today = LocalDate.now()
        var cursor = if (today.toString() in active) today else today.minusDays(1)
        var count = 0
        while (cursor.toString() in active) {
            count++
            cursor = cursor.minusDays(1)
        }
        return count
    }

    /**
     * Самая длинная серия за всё время.
     *
     * Считается по всей истории, а не по тридцати дням графика: рекорд на то и
     * рекорд, чтобы не исчезать, когда уезжает окно.
     */
    private fun bestStreak(rows: List<DayStatEntity>): Int {
        val active = rows.filter { it.active }.map { LocalDate.parse(it.day) }.sorted()
        var best = 0
        var run = 0
        var prev: LocalDate? = null
        for (day in active) {
            run = if (prev != null && prev.plusDays(1) == day) run + 1 else 1
            if (run > best) best = run
            prev = day
        }
        return best
    }

    /**
     * Отчёт целиком.
     *
     * Собирается по нажатию, а не держится наготове: тут и все карточки, и все
     * файлы уроков, и словарь — на главном экране это считалось бы после
     * каждого задания впустую.
     */
    fun openStats() {
        _stats.value = StatsState(loading = true)
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val rows = dao.days().associateBy { it.day }
            val start = LocalDate.now()
            val days = (STATS_DAYS - 1 downTo 0).map { back ->
                val key = start.minusDays(back.toLong()).toString()
                rows[key] ?: DayStatEntity(day = key)
            }
            val all = rows.values
            val lessons = repo.index().lessons

            // Дни занятий по порядку. Окно — семь дней, но не больше половины
            // прожитого: иначе «было» и «стало» перекрылись бы и сравнивали бы
            // отрезок сам с собой.
            val activeDays = all.filter { it.active }.sortedBy { it.day }
            val window = minOf(STRETCH_DAYS, activeDays.size / 2)

            // Кривая словаря — по календарю, а не по дням занятий: пропуск
            // это тоже часть истории, и полка на графике честнее склейки.
            val curve = buildList {
                var sum = 0
                val begin = activeDays.firstOrNull()?.day?.let { LocalDate.parse(it) }
                if (begin != null) {
                    var d = maxOf(begin, LocalDate.now().minusDays(CURVE_DAYS - 1L))
                    while (!d.isAfter(LocalDate.now())) {
                        sum += rows[d.toString()]?.words ?: 0
                        add(sum)
                        d = d.plusDays(1)
                    }
                }
            }

            // Доля курса меряет программу A1–A2, а не всё оглавление:
            // тематических уроков может стать сколько угодно (см. LessonRef.extra).
            val course = lessons.filter { !it.extra }
            val courseIds = course.mapTo(mutableSetOf()) { it.id }

            val doneLessons = dao.lessonProgress().sortedBy { it.completedAt }
            val cards = dao.allCards()
            val vocab = cards.filter { it.lessonId == VocabRepository.LESSON_ID }
            val meanings = vocab.filter { isMeaning(it.exerciseId) }

            _stats.value = StatsState(
                today = rows[start.toString()] ?: DayStatEntity(day = start.toString()),
                total = DayStatEntity(
                    day = "",
                    lessonSeconds = all.sumOf { it.lessonSeconds },
                    reviewSeconds = all.sumOf { it.reviewSeconds },
                    wordSeconds = all.sumOf { it.wordSeconds },
                    storySeconds = all.sumOf { it.storySeconds },
                    answers = all.sumOf { it.answers },
                    correct = all.sumOf { it.correct },
                    lessons = all.sumOf { it.lessons },
                    sessions = all.sumOf { it.sessions },
                    chunks = all.sumOf { it.chunks },
                    words = all.sumOf { it.words }
                ),
                days = days,
                lessonsDone = doneLessons.count { it.lessonId in courseIds },
                lessonsTotal = course.size,
                // Заведённая карточка и значит «задание проходили»: до первого
                // ответа её не существует. Считаем по тем же урокам, что и
                // потолок, иначе сделанного оказалось бы больше, чем всего.
                exercisesDone = cards.count { it.lessonId in courseIds },
                exercisesTotal = course.sumOf { repo.lesson(it.id).exercises.size },
                wordsIntroduced = meanings.size,
                wordsLearned = meanings.count { it.correct >= VocabRepository.LEARNED },
                wordsTotal = vocabRepo.load().words.size,
                dueLessons = dao.dueCount(now, VocabRepository.LESSON_ID),
                dueWords = dao.vocabDue(now, VocabRepository.LESSON_ID),
                activeDays = days.count { it.active },
                streak = streakNow(rows.values.toList()),
                bestStreak = bestStreak(rows.values.toList()),
                // По всей истории, а не по тридцати дням графика: витрина
                // отвечает на вопрос «сколько всего», и урезать её окном
                // значило бы занижать собственный итог.
                since = all.filter { it.active }.minOfOrNull { it.day }.orEmpty(),
                before = stretch(activeDays.take(window)),
                after = stretch(activeDays.takeLast(window)),
                wordsCurve = curve,
                saidThen = milestone(doneLessons.firstOrNull()),
                saidNow = milestone(doneLessons.lastOrNull()?.takeIf { doneLessons.size > 1 }),
                checkups = dao.checkups(),
                daysLearned = all.count { it.active },
                storiesDone = dao.storyProgress().count { it.finishedAt > 0 },
                storiesTotal = repo.stories().stories.size,
                loading = false
            )
        }
    }

    /**
     * Забрать настройки курса из репозитория по просьбе.
     *
     * Само приложение делает это при запуске молча; кнопка нужна, чтобы
     * увидеть правку сразу, не перезапуская, — и чтобы понять, дошла ли она
     * вообще.
     */
    fun refreshTuning() {
        viewModelScope.launch {
            val ok = Config.refresh(getApplication())
            _settings.value = _settings.value?.copy(tuningFetched = Config.lastFetch)
            _notice.value = if (ok) "Настройки курса обновлены." else Config.lastFetch
            refreshHome()
        }
    }

    /**
     * Проверить, нет ли свежего релиза.
     *
     * Только спрашивает — скачивание и установка отдельным нажатием: шестьдесят
     * мегабайт по мобильной сети человек должен разрешить сам, а не обнаружить
     * постфактум.
     */
    /**
     * Тихая проверка обновления — один раз за запуск приложения.
     *
     * Именно в `init`, а не в `refreshHome`: главный экран пересобирается после
     * каждого занятия, и проверка ходила бы в сеть по десять раз на дню ради
     * ответа, который меняется раз в неделю.
     *
     * Молчит, если обновления нет или спросить не вышло: строка «проверить не
     * удалось» на главном экране каждый день — это шум, а не забота.
     */
    private fun lookForUpdate() {
        updateCheckedAt = System.currentTimeMillis()
        lookForLessons()
        viewModelScope.launch {
            Trace.span("сеть: проверка обновления") { updater.check() }.getOrNull()?.let { release ->
                // Один запрос отвечает на два вопроса. Пришёл ответ про
                // **нашу** версию — значит человек уже обновился, и про новости
                // можно рассказать уведомлением. Про чужую, ещё не
                // поставленную, говорит строка на главном: уведомление там было
                // бы обещанием того, чего у него нет.
                News.tell(ctx, release.version, release.news)
                if (!release.newer) return@let
                freshRelease = release
                _home.value = _home.value.copy(update = release)
            }
        }
    }

    /** Уроки до прихода пакета — чтобы сказать, какие появились. */
    private var lessonsBefore: List<String> = emptyList()

    /** Пакет уроков скачан, но открыто занятие — применим при выходе. */
    private var lessonsPending = false

    /**
     * Пакет уроков (0.51): новые уроки без нового APK. Скачивается сам, без
     * кнопки, — весит сотни килобайт. Посреди занятия не применяется.
     */
    private fun lookForLessons() {
        viewModelScope.launch {
            val before = runCatching { repo.index().lessons.map { it.id } }.getOrDefault(emptyList())
            when (Trace.span("сеть: пакет уроков") { LessonPack(ctx).update() }) {
                is LessonPack.Outcome.NeedsApp ->
                    say("Есть новые уроки — для них нужно обновить приложение")
                is LessonPack.Outcome.Installed -> {
                    lessonsBefore = before
                    if (_session.value == null && _story.value == null) applyLessons()
                    else lessonsPending = true
                }
                LessonPack.Outcome.Nothing -> Unit
            }
        }
    }

    private fun applyLessons() {
        lessonsPending = false
        Content.refresh(ctx)
        viewModelScope.launch {
            val now = runCatching { repo.index().lessons.map { it.id } }.getOrDefault(emptyList())
            val added = now - lessonsBefore.toSet()
            refreshHome()
            say(if (added.isEmpty()) "Уроки обновлены" else "Новые уроки: ${added.joinToString()}")
        }
    }

    fun checkUpdate() {
        _settings.value = _settings.value?.copy(updateState = "Проверяю…")
        viewModelScope.launch {
            updater.check()
                .onSuccess { release ->
                    freshRelease = release.takeIf { it.newer }
                    _home.value = _home.value.copy(update = freshRelease)
                    _settings.value = _settings.value?.copy(
                        update = release,
                        updateState = if (release.newer) {
                            "Есть ${release.version} — ${release.sizeMb} МБ"
                        } else {
                            "Установлена последняя версия"
                        }
                    )
                }
                .onFailure {
                    _settings.value = _settings.value?.copy(
                        updateState = "Не вышло проверить: ${it.message}"
                    )
                }
        }
    }

    /**
     * Скачать и отдать системному установщику.
     *
     * Разрешение на установку спрашивается ровно тогда, когда оно нужно:
     * заранее оно выглядело бы как требование неизвестно зачем.
     */
    fun installUpdate() {
        val release = freshRelease ?: return
        if (!updater.canInstall()) {
            say("Разреши установку из этого приложения — открываю настройки системы")
            updater.askForInstallRights()
            return
        }
        // Второе нажатие во время скачивания начало бы всё заново: каталог
        // чистится перед закачкой, и первый проход писал бы в удалённый файл.
        if (download.value != null) return
        // Качает служба (0.51): приложение можно свернуть, а скачанное
        // ставится нажатием на уведомление.
        say("Скачиваю ${release.sizeMb} МБ — можно свернуть, по готовности придёт уведомление")
        com.crnogorski.trener.work.UpdateWork.start(ctx, release) { say(it) }
    }

    /**
     * Сказать про обновление и в настройки, и всплывающей строкой.
     *
     * Нажать «обновить» можно с главного экрана, где настроек не видно: без
     * всплывающей строки скачивание шестидесяти мегабайт шло бы молча, и
     * человек успел бы нажать второй раз.
     */
    private fun say(text: String) {
        _settings.value = _settings.value?.copy(updateState = text)
        _notice.value = text
    }

    fun closeStats() {
        _stats.value = null
    }

    fun openCorpus() {
        _corpus.value = true
    }

    fun closeCorpus() {
        _corpus.value = false
    }

    /**
     * Закрыть заставку — и вместе с ней занятие.
     *
     * Обычного экрана «готово» у ежедневного задания больше нет: заставка его и
     * заменила, а два подряд экрана с одним и тем же смыслом читались бы как
     * недоделка.
     */
    /**
     * Похвалить, если день сделан.
     *
     * До 1.99 заставка показывалась только после ежедневного задания и
     * только когда на сегодня брать было нечего вовсе. Довод был такой:
     * «выбранный бюджет — это ещё не разобранный день, хвалить за это значит
     * хвалить за таймер».
     *
     * **Решение отменено владельцем 20.09.2026**: «хочу сейчас новые
     * истории пройти, а не предложенное, и это должно быть зачтено в
     * ежедневный минимум». Старое правило наказывало за самостоятельность:
     * час чтения историй не давал костра никогда, потому что человек
     * занимался не тем, что предложило приложение.
     *
     * Теперь поводов два, и хватает любого: **норма времени выполнена**
     * — чем бы человек ни занимался, — **или** день разобран до конца, как
     * было раньше. Второе оставлено нарочно: разобранный день бывает и
     * короче пятнадцати минут, и он заслуживает костра не меньше.
     *
     * **Один раз за день.** Норма выполняется однажды, а занятий после этого
     * может быть ещё три; отметка живёт в [Pace], рядом с потраченными
     * минутами — там же, где считается сама норма.
     *
     * [state] есть только у занятия: по нему заставка узнаёт про заход без
     * единой ошибки. У истории его нет, и фраза берётся по серии дней.
     */
    private suspend fun maybeCelebrate(state: SessionState?) {
        if (pace.celebratedToday()) return
        // Порядок важен: `budgetDone` — это чтение настроек, а `buildDaily` —
        // самая тяжёлая работа в приложении. Когда норма выполнена, плана можно
        // не собирать вовсе.
        val earned = pace.budgetDone() ||
            (state?.daily == true && buildDaily().nothingLeft)
        if (!earned) return
        pace.noteCelebrated()
        _splash.value = buildSplash(state)
    }

    fun closeSplash() {
        _splash.value = null
        // Заставку можно открыть и из настроек, руками: тогда закрывать нечего.
        if (_session.value != null) exitSession()
    }

    /** Показать заставку не занимаясь — кнопка внизу настроек. */
    fun previewSplash() {
        viewModelScope.launch { _splash.value = buildSplash(null) }
    }

    /**
     * Что показать на заставке.
     *
     * Считается **после** того, как занятие записано в день: иначе минуты и
     * серия отставали бы ровно на это занятие — то самое, за которое хвалим.
     */
    private suspend fun buildSplash(state: SessionState?): SplashState {
        val rows = dao.days()
        val today = rows.firstOrNull { it.day == LocalDate.now().toString() }
        // Без занятия (показ из настроек) считаем по всему дню: это честные
        // числа, а не выдуманные ради красивого снимка.
        val answers = state?.items?.size ?: today?.answers ?: 0
        val right = state?.correct ?: today?.correct ?: 0
        val accuracy = if (answers > 0) right * 100 / answers else 0
        val streak = streakNow(rows)
        val vocab = dao.vocabCards(VocabRepository.LESSON_ID)
        val learned = vocab.count {
            isMeaning(it.exerciseId) && it.correct >= VocabRepository.LEARNED
        }
        // Лестница без тематических уроков — **оба** числа разом.
        // Раньше знаменатель фильтровался, а числитель нет, и
        // заставка показывала «2 из 60» там, где отчёт говорил
        // «1/60»: закрытый t02 попадал в числитель, но не в
        // потолок. Пока закрытых уроков было ноль, это не было
        // видно; с ростом тематических дошло бы до «65 из 60».
        val courseIds = repo.index().lessons.filter { !it.extra }.map { it.id }.toSet()
        val lessons = dao.lessonProgress().count { it.lessonId in courseIds }
        val (phrase, gloss) = splashPhrase(
            streak = streak,
            accuracy = accuracy,
            answers = answers,
            firstDay = rows.count { it.active } <= 1
        )
        return SplashState(
            phrase = phrase,
            gloss = gloss,
            streak = streak,
            minutes = minutesOf(today?.seconds ?: 0),
            answers = answers,
            accuracy = accuracy,
            footer = buildList {
                val fresh = today?.words ?: 0
                if (fresh > 0) add("+$fresh новых слов")
                if (learned > 0) add("$learned выучено")
                // Оба числа — по лестнице без тематических уроков
                // (см. LessonRef.extra). Расходились дважды и по-разному:
                // сперва знаменатель шёл по всему оглавлению («0 из 62»
                // против «0 из 60»), потом числитель считал и тематические
                // («2 из 60» против «1/60»). Видно это только глазами и
                // только рядом с отчётом.
                add("курс: $lessons из ${courseIds.size}")
            }.joinToString("  ·  ")
        )
    }

    /**
     * Фраза дня: черногорская, с переводом.
     *
     * Не одна на все случаи, и это главное в ней. Одна и та же надпись на
     * седьмой раз перестаёт читаться вовсе, а так заставка каждый раз говорит
     * что-то про сегодняшний день. Заодно и учит: экран-награда — единственное
     * место, где фразу читают без всякого задания.
     *
     * Порядок проверок — от редкого к обычному. Занятие без единой ошибки реже
     * длинной серии, поэтому идёт первым; ошибка на последнем задании не должна
     * отменять неделю подряд, поэтому серия идёт раньше «просто дня».
     */
    private fun splashPhrase(
        streak: Int,
        accuracy: Int,
        answers: Int,
        firstDay: Boolean
    ): Pair<String, String> = when {
        // Пять заданий — порог, ниже которого «без ошибок» ничего не значит.
        answers >= 5 && accuracy == 100 -> "Bez greške!" to "без единой ошибки"
        streak >= 7 -> "Nema predaje!" to "сдаваться не будем"
        streak >= 3 -> "Dan po dan!" to "день за днём"
        firstDay -> "Počelo je!" to "началось"
        else -> "Samo naprijed!" to "только вперёд"
    }

    /**
     * Раскладывает список по кругу, чтобы подряд не шли задания одного урока.
     *
     * Порядок внутри урока сохраняется — самое старое остаётся первым, — но
     * между уроками идёт чередование. Без этого повторение выходило пачками:
     * задания урока заводятся в один день, получают одинаковые интервалы и
     * становятся просроченными тоже разом, а сортировка по дате ставила их
     * подряд. Занятие из-за этого читалось как «опять седьмой урок», что и
     * попало в жалобу.
     */
    private fun <T> spread(items: List<T>, key: (T) -> String): List<T> {
        val queues = LinkedHashMap<String, MutableList<T>>()
        items.forEach { queues.getOrPut(key(it)) { mutableListOf() } += it }
        val out = ArrayList<T>(items.size)
        while (out.size < items.size) {
            queues.values.forEach { queue ->
                if (queue.isNotEmpty()) out += queue.removeAt(0)
            }
        }
        return out
    }

    private fun isMeaning(id: String) = id.endsWith("-" + VocabKind.Meaning.key)

    private fun isBackCard(id: String) = id.endsWith("-" + VocabKind.Recall.key)

    /**
     * Словарная сессия: просроченное, потом новые слова, потом открывшееся.
     *
     * Порядок именно такой и он не косметический. Сперва доделать сегодняшние
     * повторения, потом добавлять новое — иначе словарь превращается в долг,
     * который растёт быстрее, чем отдаётся.
     */
    /**
     * Словарная сессия: просроченное, потом новые слова, потом открывшееся.
     *
     * Порядок именно такой и он не косметический. Сперва доделать сегодняшние
     * повторения, потом добавлять новое — иначе словарь превращается в долг,
     * который растёт быстрее, чем отдаётся.
     *
     * [back] — направление: с русского или на русский. [practice] — прогон вне
     * расписания: берётся всё незаученное, начиная с самого шаткого, новых
     * слов не добавляется и интервалы не двигаются. Тренироваться так можно
     * сколько угодно — в этом и смысл.
     */
    fun startVocab(back: Boolean = false, practice: Boolean = false) {
        viewModelScope.launch {
            val file = vocabRepo.load()
            if (file.words.isEmpty()) {
                _home.value = _home.value.copy(error = "Словарь не загрузился.")
                return@launch
            }
            val now = System.currentTimeMillis()
            val all = dao.vocabCards(VocabRepository.LESSON_ID)
            val cards = all.filter { isBackCard(it.exerciseId) == back }
            val byId = all.associateBy { it.exerciseId }
            val words = file.words.associateBy { it.id }
            val forms = formsFor(cards, words)
            val items = mutableListOf<SessionItem>()

            fun add(ex: Exercise?) {
                if (ex != null && items.size < VOCAB_LIMIT) {
                    items += SessionItem(VocabRepository.LESSON_ID, ex)
                }
            }

            if (practice) {
                // Самое шаткое вперёд: сколько раз ответили верно за вычетом
                // двойного веса ошибок. Выученное (десять верных) не берём —
                // тренировать его незачем, оно вернётся по расписанию.
                // Отложенное не берём. Тренировка нарочно не смотрит на срок —
                // в том и смысл, — но «Отложить на потом» это не расписание, а
                // прямое «мне это сейчас не нужно», и обходить его тренировкой
                // нельзя: проверено на телефоне, отложенное слово возвращалось
                // в тот же день и набирало верные ответы.
                cards.filter {
                    it.correct < VocabRepository.LEARNED && !Scheduler.snoozed(it, now)
                }
                    .sortedBy { it.correct - it.lapses * 2 }
                    .forEach {
                        add(vocabExercise(file, words, forms, it.exerciseId, it.repetitions))
                    }
            } else {
                // **Половина захода — новые слова, пока пул не набран.**
                //
                // Заведено по жалобе владельца: «всё выглядит так, что
                // повторяются одни и те же слова». Так и было: просроченное
                // шло первым и занимало заход целиком, новым слотов не
                // доставалось, и словарь крутился на тех же трёх десятках.
                //
                // Половина, а не всё: заход только из новых слов перестал бы
                // быть повторением вовсе, и выученного в словаре не завелось
                // бы никогда. Половина, а не треть, — потому что пул в
                // триста слов иначе набирается месяц.
                val fresh = mutableListOf<SessionItem>()
                addFreshVocab(file, byId, fresh, back, pool = true)

                val due = mutableListOf<SessionItem>()
                cards.filter { it.dueAt <= now }.sortedBy { it.dueAt }.forEach { card ->
                    vocabExercise(file, words, forms, card.exerciseId, card.repetitions)?.let {
                        due += SessionItem(VocabRepository.LESSON_ID, it)
                    }
                }

                val half = VOCAB_LIMIT / 2
                items += (fresh.take(half) + due + fresh.drop(half)).take(VOCAB_LIMIT)
            }

            // Пары идут первыми: знакомство раньше проверки. Слово, впервые
            // взятое в этом заходе, встретится сперва на экране пар и лишь
            // потом в задании на набор — до 1.38 первой встречей был сразу
            // набор, то есть требование написать слово, которого человек ещё
            // ни разу не видел.
            //
            // Катина сборка: экранов пар на вкладке «Слова» пять, а не два, и
            // идут они **не подряд, а разнесёнными по заходу** (просьба Кати):
            // первый — знакомством в начале, остальные — через равные
            // промежутки между карточками.
            val screens = matchScreens(words, byId, items, all, now, TAB_MATCH_SCREENS)
                .map { SessionItem(VocabRepository.LESSON_ID, it) }
            if (screens.isNotEmpty()) {
                val body = items.toList()
                items.clear()
                items += screens.first()
                val rest = screens.drop(1)
                val step = if (rest.isEmpty()) 0
                else (body.size / (rest.size + 1)).coerceAtLeast(1)
                var next = 0
                body.forEachIndexed { i, item ->
                    items += item
                    if (next < rest.size && step > 0 && i + 1 == step * (next + 1)) {
                        items += rest[next++]
                    }
                }
                // Карточек мало — оставшиеся экраны в хвост, лишь бы не подряд
                // с первым.
                items += rest.drop(next)
            }

            if (!practice) vocabRepo.noteIntroduced(freshWords(items, byId))

            if (items.isEmpty()) {
                refreshHome()
                _home.value = _home.value.copy(
                    error = if (practice) "Тренировать пока нечего — сперва заведи слова."
                    else "На сегодня всё. Новые слова откроются завтра."
                )
                return@launch
            }

            _session.value = SessionState(
                title = if (back) "Слова: на русский" else "Слова",
                note = if (practice) {
                    "Тренировка вне расписания: счёт идёт, интервалы не двигаются."
                } else {
                    ""
                },
                items = items,
                // Как повторение, а не как урок: словарь не «проходят до конца»,
                // и запись в lesson_progress означала бы, что урок «vocab»
                // пройден — она бы переписывалась каждой сессией и уехала бы
                // в копию прогресса.
                isReview = true,
                practice = practice,
                shownAt = System.currentTimeMillis(),
                glossary = repo.glossary()
            )
        }
    }

    /**
     * Перевёртыши: русское значение на лицевой стороне, слово надо сказать.
     *
     * Просьба владельца после месяца с таким же виджетом на домашнем экране:
     * «хочу вот такие перевёртыши прямо в приложении в разделе слов, только
     * надо слово произносить».
     *
     * **Очередь взята у виджета, а не у расписания**, и это осознанно. Виджет
     * показывает всё, что в обороте, самое шаткое вперёд, — ровно потому за
     * него и берутся по десять раз на дню. Заход, который на половине дней
     * отвечал бы «на сегодня всё», этой привычки не получил бы никогда.
     *
     * Но долг всё же идёт первым: карточку, которую расписание и так
     * спрашивает сегодня, перевёртыш спрашивает по-настоящему, и двигается
     * она обычным ответом (см. [SessionState.offSchedule]).
     *
     * Новые слова — половиной вперёд, как на словарной вкладке. Без этого
     * очередь оборота заняла бы заход целиком и новых слов не появлялось бы
     * вовсе: ровно та беда, которую чинили в 1.75 и снова в 4.15.
     *
     * Ступеней (падежей, особых форм) тут нет и быть не может: таблицу вслух
     * не скажешь. Перевёртыш спрашивает одно — как это слово по-черногорски.
     */
    fun startFlip(forms: Boolean = false) {
        viewModelScope.launch {
            if (vocabRepo.load().words.isEmpty()) {
                _home.value = _home.value.copy(error = "Словарь не загрузился.")
                return@launch
            }
            val items = flipBatch(forms, emptySet())
            if (items.isEmpty()) {
                refreshHome()
                _home.value = _home.value.copy(
                    error = if (forms) "Форм пока нет: они открываются, когда слово выучено в словаре."
                    else "Слов пока нет: они появятся, когда пройдёшь первый урок."
                )
                return@launch
            }
            _session.value = SessionState(
                title = if (forms) "Перевёртыши: формы" else "Перевёртыши",
                note = "",
                items = items,
                isReview = true,
                offSchedule = true,
                endless = true,
                flipForms = forms,
                shownAt = System.currentTimeMillis(),
                glossary = repo.glossary()
            )
        }
    }

    /**
     * Следующая порция перевёртышей — для начала захода и для его
     * продолжения (4.21: заход бесконечный, см. [SessionState.endless]).
     *
     * [skip] — карточки последней порции. Без него только что отвеченное
     * шаткое слово вставало бы снова первым: верный ответ прибавляет к счёту
     * единицу, а сортировка «самое шаткое вперёд» от одной единицы почти не
     * меняется. Если кроме них брать нечего (словарь крошечный), берём и их:
     * пустая порция закончила бы бесконечный заход.
     */
    private suspend fun flipBatch(forms: Boolean, skip: Set<String>): List<SessionItem> {
        val batch = if (forms) formBatch(skip) else wordBatch(skip)
        return batch.ifEmpty { if (skip.isEmpty()) batch else flipBatch(forms, emptySet()) }
    }

    /**
     * Порция перевёртышей слов: русское значение, слово надо сказать.
     *
     * **Очередь взята у виджета, а не у расписания**, и это осознанно. Виджет
     * показывает всё, что в обороте, самое шаткое вперёд, — ровно потому за
     * него и берутся по десять раз на дню. Но долг всё же идёт первым:
     * карточку, которую расписание и так спрашивает сегодня, перевёртыш
     * спрашивает по-настоящему (см. [SessionState.offSchedule]).
     *
     * Новые слова — половиной вперёд, как на словарной вкладке. Без этого
     * очередь оборота заняла бы заход целиком и новых слов не появлялось бы
     * вовсе: ровно та беда, которую чинили в 1.75 и снова в 4.15.
     */
    private suspend fun wordBatch(skip: Set<String>): List<SessionItem> {
        val file = vocabRepo.load()
        if (file.words.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val all = dao.vocabCards(VocabRepository.LESSON_ID)
        val byId = all.associateBy { it.exerciseId }
        val words = file.words.associateBy { it.id }
        val mean = all.filter { isMeaning(it.exerciseId) }

        fun flip(word: VocabWord) = SessionItem(VocabRepository.LESSON_ID, file.flipFor(word))
        fun flipById(id: String): SessionItem? {
            val lemma = VocabRepository.lemmaOf(id) ?: return null
            return words[lemma]?.let { flip(it) }
        }

        // Отложенное рукой не берём нигде — «уйти из глаз» значит отовсюду.
        val live = mean.filter { !Scheduler.snoozed(it, now) && it.exerciseId !in skip }
        val due = live.filter { it.dueAt <= now }
            .sortedBy { it.dueAt }
            .take(VOCAB_LIMIT)
            .mapNotNull { flipById(it.exerciseId) }
        val shaky = live.filter { it.dueAt > now && it.correct < VocabRepository.LEARNED }
            .sortedBy { it.correct - it.lapses * 2 }
            .take(VOCAB_LIMIT)
            .mapNotNull { flipById(it.exerciseId) }

        // Новые слова — те, у которых карточки значения нет вовсе, в порядке
        // частоты. Потолок тот же, что у словарной вкладки: пул незаученных.
        val budget = (POOL_TARGET - mean.count { it.correct < VocabRepository.LEARNED })
            .coerceAtLeast(0)
        val fresh = file.words.asSequence()
            .filter { !byId.containsKey(VocabRepository.cardId(it.id, VocabKind.Meaning)) }
            .take(minOf(budget, VOCAB_LIMIT))
            .map { flip(it) }
            .toList()

        val half = VOCAB_LIMIT / 2
        val items = (fresh.take(half) + due + shaky + fresh.drop(half))
            .distinctBy { it.exercise.id }
            .take(VOCAB_LIMIT)

        // Норма новых слов отмечается по тому, что реально попало в порцию:
        // перевёртыш заводит карточку так же, как обычное задание.
        vocabRepo.noteIntroduced(freshWords(items, byId))
        return items
    }

    /**
     * Порция перевёртышей форм: рамка с пропуском — «вин. ед. · Vidim ___.
     * (kuća)», — сказать надо нужную форму (4.19, просьба владельца: «хочу
     * видеть слова в разных формах… отдельной кнопкой»).
     *
     * Слова — те, до которых дошла ступень склонения: у `decl` уже есть
     * карточка (таблицу показали), долг первым, потом самое шаткое. Половину
     * порции отдаём словам, чьё значение уже выучено, а таблицы ещё не было:
     * иначе на свежей установке форм не нашлось бы вовсе. Им расписание не
     * трогается — первая встреча с парадигмой остаётся за таблицей (см.
     * `Exercise.Card.form`).
     *
     * Ячейка у каждого слова случайная: за несколько заходов слово показывается
     * в разных формах. Порция собирается один раз, под пальцем ничего не
     * меняется.
     */
    private suspend fun formBatch(skip: Set<String>): List<SessionItem> {
        val file = vocabRepo.load()
        if (file.words.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val all = dao.vocabCards(VocabRepository.LESSON_ID)
        val byId = all.associateBy { it.exerciseId }
        val words = file.words.associateBy { it.id }
        val patternKey = "-" + VocabKind.Pattern.key

        val decl = all.filter {
            it.exerciseId.endsWith(patternKey) && !Scheduler.snoozed(it, now) &&
                it.exerciseId !in skip
        }
        val due = decl.filter { it.dueAt <= now }.sortedBy { it.dueAt }
        val shaky = decl.filter { it.dueAt > now }.sortedBy { it.correct - it.lapses * 2 }
        val seen = (due + shaky).take(VOCAB_LIMIT)
            .mapNotNull { words[VocabRepository.lemmaOf(it.exerciseId) ?: return@mapNotNull null] }

        // Значение выучено, таблицы ещё не было. Отложенное слово сюда не
        // попадает само: у него отложена и карточка значения.
        val fresh = file.words.asSequence()
            .filter { it.hasForms }
            .filter {
                val declId = VocabRepository.cardId(it.id, VocabKind.Pattern)
                !byId.containsKey(declId) && declId !in skip
            }
            .filter { w ->
                val mean = byId[VocabRepository.cardId(w.id, VocabKind.Meaning)]
                mean != null && vocabLearned(byId, mean.exerciseId) &&
                    !Scheduler.snoozed(mean, now)
            }
            .take(VOCAB_LIMIT)
            .toList()

        val half = VOCAB_LIMIT / 2
        val picked = (fresh.take(half) + seen + fresh.drop(half))
            .distinctBy { it.id }
            .take(VOCAB_LIMIT)
        val forms = vocabRepo.formsOf(picked)
        return picked.mapNotNull { w ->
            file.formFlipFor(vocabRepo.hydrate(w, forms), kotlin.random.Random.nextInt(1000))
                ?.let { SessionItem(VocabRepository.LESSON_ID, it) }
        }
    }

    /**
     * Добавляет в сессию то, что открылось: новые слова и следующие ступени.
     *
     * Обратный перевод новых слов не заводит: слово попадает в него уже
     * заведённым. Дневная норма поэтому одна на оба направления — считается
     * она по словам, а не по карточкам.
     */
    private suspend fun addFreshVocab(
        file: VocabFile,
        byId: Map<String, CardEntity>,
        items: MutableList<SessionItem>,
        back: Boolean,
        /**
         * Считать новые слова по **пулу**, а не по дневной норме.
         *
         * Так работает словарная вкладка: там счёт идёт на слова, и норма в
         * десять штук не дала бы набрать пул в триста. Ежедневное задание
         * оставлено на норме — там счёт идёт на минуты, и пул перекосил бы
         * занятие в сторону словаря.
         */
        pool: Boolean = false
    ) {
        fun add(ex: Exercise?) {
            if (ex != null && items.size < VOCAB_LIMIT) {
                items += SessionItem(VocabRepository.LESSON_ID, ex)
            }
        }

        if (back) {
            for (word in file.words) {
                if (items.size >= VOCAB_LIMIT) break
                if (!byId.containsKey(VocabRepository.cardId(word.id, VocabKind.Meaning))) continue
                if (byId.containsKey(VocabRepository.cardId(word.id, VocabKind.Recall))) continue
                add(file.exerciseFor(word, VocabKind.Recall))
            }
            return
        }

        // Следующая ступень у слов, где предыдущая усвоена, — ПЕРЕД новыми
        // словами, а не после. Порядок был обратный, и это ошибка: очередь
        // просроченного со временем упирается в потолок сессии, и падежи не
        // получали бы слота уже никогда. Открыть следующую ступень у слова,
        // которое человек уже знает, и дешевле, и полезнее, чем завести ещё
        // одно незнакомое.
        //
        // Своей дневной нормы у ступеней нет: их темп и так задан тем, как
        // быстро усваивается предыдущая.
        for (word in file.words) {
            if (items.size >= VOCAB_LIMIT) break
            if (!vocabLearned(byId, VocabRepository.cardId(word.id, VocabKind.Meaning))) continue

            val declId = VocabRepository.cardId(word.id, VocabKind.Pattern)
            // `hasForms` — это число из самого слова, а не парадигма:
            // проход по всем словам не должен читать формы вообще.
            if (word.hasForms && !byId.containsKey(declId)) {
                // Карточки ещё нет — значит это первая встреча с парадигмой, и
                // показывать её надо образцом: соседи по типу склонения делают
                // видимым правило, а не таблицу одного слова.
                add(
                    file.exerciseFor(
                        vocabRepo.withForms(word),
                        VocabKind.Pattern,
                        mates = vocabRepo.mates(word)
                    )
                )
                continue
            }
            if (!vocabLearned(byId, declId)) continue
            val form = word.odd.firstOrNull {
                !byId.containsKey(VocabRepository.cardId(word.id, VocabKind.Odd, it))
            } ?: continue
            add(file.exerciseFor(vocabRepo.withForms(word), VocabKind.Odd, form))
        }

        // Новые слова: по пулу или по дневной норме.
        //
        // Пул считается по **незаученным словам в обороте**, а не по всем
        // заведённым: выученное из расписания уходит и место в пуле
        // освобождает, иначе пул однажды забился бы намертво и новые слова
        // прекратились бы навсегда.
        var taken = 0
        val rotation = byId.values.count {
            isMeaning(it.exerciseId) && it.correct < VocabRepository.LEARNED
        }
        val budget =
            if (pool) (POOL_TARGET - rotation).coerceAtLeast(0)
            else (NEW_WORDS_PER_DAY - vocabRepo.introducedToday()).coerceAtLeast(0)
        for (word in file.words) {
            if (taken >= budget || items.size >= VOCAB_LIMIT) break
            if (byId.containsKey(VocabRepository.cardId(word.id, VocabKind.Meaning))) continue
            val before = items.size
            add(file.exerciseFor(word, VocabKind.Meaning))
            if (items.size > before) taken++
        }
    }

    /**
     * Экраны пар из слов, которые и так попали в набор.
     *
     * Отдельного отбора слов у пар нет, и это главное решение здесь. Экран
     * собирается из того, что сессия уже взяла: сперва новые слова этого
     * захода, потом самые шаткие из его же знакомых. Так пары не заводят
     * ничего сверх дневной нормы (её отмерил [addFreshVocab]) и не тянут в
     * занятие слов, которых в нём иначе не было бы, — экран получается
     * знакомством с тем, что через минуту спросят набором.
     *
     * Добор со стороны ([spare]) нужен на случай, когда своих слов не набралось
     * на экран: тогда берутся самые шаткие из всех незаученных. Экран из двух
     * пар не собираем вовсе — см. `MATCH_MIN`.
     *
     * Два ограничения на состав, и оба обязательные:
     *
     *  * **одна пара на лемму.** Слово стоит в очереди дважды — в обе стороны,
     *    — и обе его карточки дали бы на экране две одинаковые плашки;
     *  * **одинаковых толкований на экране быть не должно.** Две «спины» в
     *    левом столбце не различить ничем, и человек ошибётся не по незнанию,
     *    а потому что задание невозможное. Слово с занятым толкованием просто
     *    не берётся.
     *
     * Годятся только карточки значения и обратного перевода: падеж и особая
     * форма спрашивают не «что это слово значит», и сопоставлять там нечего.
     */
    private fun matchScreens(
        words: Map<String, VocabWord>,
        byId: Map<String, CardEntity>,
        pool: List<SessionItem>,
        spare: List<CardEntity>,
        now: Long,
        screens: Int = VocabRepository.MATCH_SCREENS
    ): List<Exercise.Match> {
        fun pairable(id: String) = isMeaning(id) || isBackCard(id)
        fun shaky(card: CardEntity) = card.correct - card.lapses * 2

        val mine = pool.map { it.exercise.id }.filter(::pairable)
        val fresh = mine.filter { it !in byId }
        val known = mine.filter { it in byId }.sortedBy { shaky(byId.getValue(it)) }
        // Добор со стороны не берёт то, чей срок ещё не пришёл, — и это про
        // «Отложить на потом». Отложенное слово отличается от прочих только
        // далёкой датой (`Scheduler.snooze` сдвигает `dueAt` на две недели),
        // и без этой проверки оно возвращалось сюда в тот же день: добор
        // смотрел на «незаученное», но не на срок. Проверено на телефоне —
        // отложенное `dobro` пришло в парах через двадцать минут и успело
        // набрать два верных ответа.
        //
        // Своих слов сессии это не касается: они уже отобраны по сроку.
        val extra = spare
            .filter {
                pairable(it.exerciseId) &&
                    it.correct < VocabRepository.LEARNED &&
                    !Scheduler.snoozed(it, now)
            }
            .sortedBy(::shaky)
            .map { it.exerciseId }

        val size = VocabRepository.MATCH_PAIRS
        val cap = size * screens
        val pairs = mutableListOf<MatchPair>()
        val lemmas = mutableSetOf<String>()
        val glosses = mutableSetOf<String>()
        for (cardId in fresh + known + extra) {
            if (pairs.size >= cap) break
            val lemma = VocabRepository.lemmaOf(cardId) ?: continue
            if (lemma in lemmas) continue
            val word = words[lemma] ?: continue
            val pair = matchPairFor(cardId, word) ?: continue
            if (!glosses.add(pair.ru)) continue
            lemmas += lemma
            pairs += pair
        }
        // Слов хватает на все экраны — каждое слово на одном экране. Так же
        // и в ежедневном задании: там экранов прежние два, и повторять слова
        // ради них незачем.
        if (pairs.size >= cap || screens <= VocabRepository.MATCH_SCREENS) {
            return pairs.chunked(size)
                .filter { it.size >= VocabRepository.MATCH_MIN }
                .map { matchExercise(it) }
        }
        if (pairs.size < VocabRepository.MATCH_MIN) return emptyList()

        // Не хватает (в Катином словаре после первого урока слов пятнадцать) —
        // слова повторяются, но **не на одном экране**: каждый следующий экран
        // берёт очередные пары по кругу. Повтор слова через несколько заданий —
        // это и есть та разнесённость, ради которой экраны разнесены.
        val perScreen = minOf(size, pairs.size)
        return (0 until screens).map { s ->
            matchExercise(List(perScreen) { k -> pairs[(s * perScreen + k) % pairs.size] })
        }.distinctBy { ex -> ex.pairs.map { it.cardId }.toSet() }
    }

    /**
     * Сколько новых слов в наборе.
     *
     * Новое — то, у чего карточки значения ещё не было. Считается по готовому
     * набору, а не по ходу сборки: ежедневное задание режет набранное по
     * времени, и отметить норму до обрезки значило бы потратить день на слова,
     * которых человек не увидит.
     *
     * Экран пар считается наравне с набором: он тоже заводит карточку
     * (`Scheduler.metCard`), то есть тоже вводит слово. Не считать его значило
     * бы недосчитаться ровно тех слов, у которых бюджет срезал задание на
     * набор, а знакомство оставил. Отсюда же `distinct`: одно и то же слово
     * стоит и в паре, и заданием, а введено оно один раз.
     */
    private fun freshWords(items: List<SessionItem>, byId: Map<String, CardEntity>): Int =
        items.flatMap { item ->
            (item.exercise as? Exercise.Match)?.pairs?.map { it.cardId }
                ?: listOf(item.exercise.id)
        }.distinct().count { isMeaning(it) && !byId.containsKey(it) }

    private fun vocabLearned(cards: Map<String, CardEntity>, id: String): Boolean =
        (cards[id]?.repetitions ?: 0) >= LEARNED_REPS

    /**
     * Задание по идентификатору карточки.
     *
     * У образца склонения ячейка выбирается по числу повторений: не случайно —
     * иначе одно и то же повторение показывало бы разное при каждой
     * перерисовке экрана.
     */
    private fun vocabExercise(
        file: VocabFile,
        words: Map<String, VocabWord>,
        forms: Map<String, List<VocabForm>>,
        id: String,
        repetitions: Int
    ): Exercise? {
        val word = words[VocabRepository.lemmaOf(id) ?: return null] ?: return null
        return when {
            id.endsWith("-" + VocabKind.Recall.key) ->
                file.exerciseFor(word, VocabKind.Recall)
            id.endsWith("-" + VocabKind.Meaning.key) ->
                file.exerciseFor(word, VocabKind.Meaning)
            // Только эти два вида карточек спрашивают парадигму, и только
            // ради них приходится читать полосу форм.
            id.endsWith("-" + VocabKind.Pattern.key) ->
                file.exerciseFor(
                    vocabRepo.hydrate(word, forms),
                    VocabKind.Pattern,
                    repetitions = repetitions,
                    // Соседи нужны только показу, а он бывает при нуле
                    // повторений: в остальных случаях за ними не ходим.
                    mates = if (repetitions == 0) {
                        vocabRepo.matesOf(vocabRepo.hydrate(word, forms), words, forms)
                    } else {
                        emptyList()
                    }
                )
            else -> id.substringAfter("-" + VocabKind.Odd.key + "-", "")
                .takeIf { it.isNotBlank() }
                ?.let { file.exerciseFor(vocabRepo.hydrate(word, forms), VocabKind.Odd, it) }
        }
    }

    /**
     * Парадигмы для карточек, которые сейчас будут построены.
     *
     * Спрашиваем не по всему словарю, а по этим карточкам: полоса читается
     * только та, в которую попали их слова, — обычно одна.
     */
    private suspend fun formsFor(
        cards: Collection<CardEntity>,
        words: Map<String, VocabWord>
    ): Map<String, List<VocabForm>> = vocabRepo.formsOf(
        cards.mapNotNull { words[VocabRepository.lemmaOf(it.exerciseId)] }
    )

    /**
     * Срез: одна и та же проверка, повторяемая время от времени.
     *
     * Всё остальное в отчёте отвечает на вопрос «сколько я занимался»; срез —
     * единственное, что отвечает на «стал ли я знать больше». Разница в том,
     * что обычные числа мерят каждый день **разный** материал разной
     * трудности, а срез спрашивает одинаково, поэтому два его результата можно
     * честно поставить рядом.
     *
     * Спрашивается перевод **на черногорский** — то есть порождение, а не
     * узнавание: узнать слово среди других легче, и по узнаванию уровень
     * завышается.
     *
     * Слова берутся **из всего словаря, а не из пройденных**. Это важнее всего
     * прочего: выборка только из выученного мерила бы, помнит ли человек свои
     * карточки, а надо — сколько он знает вообще. Отсюда и низкий результат
     * первого среза: он честный.
     *
     * Подсказок по словам тут нет вовсе (`glossary` пустой): подсказка
     * превратила бы измерение в упражнение.
     */
    fun startCheckup() {
        viewModelScope.launch {
            val file = vocabRepo.load()
            if (file.words.isEmpty()) {
                _notice.value = "Словарь не загрузился."
                return@launch
            }
            val size = file.words.size
            val perBand = CHECKUP_ITEMS / CHECKUP_BANDS
            val picked = (0 until CHECKUP_BANDS).flatMap { band ->
                // Полоса — это просто отрезок списка: словарь лежит по
                // убыванию частоты. Проверено, а не принято на веру — порядок
                // в words.json сверен с частотным списком srLex (`sr_50k`) на
                // тех 1010 словах, что нашлись в обоих: корреляция рангов
                // 0,82, медианный частотный ранг по полосам 5 000, 18 000 и
                // 35 000. То есть полосы действительно разной частоты, а не
                // три случайные трети.
                val from = size * band / CHECKUP_BANDS
                val to = size * (band + 1) / CHECKUP_BANDS
                file.words.subList(from, to).shuffled().take(perBand)
            }.shuffled()

            val items = picked.mapNotNull { word ->
                file.exerciseFor(word, VocabKind.Meaning)
                    ?.let { SessionItem(VocabRepository.LESSON_ID, it) }
            }
            if (items.isEmpty()) {
                _notice.value = "Срез не собрался."
                return@launch
            }

            checkupStartedAt = System.currentTimeMillis()
            _session.value = SessionState(
                title = "Срез",
                note = "Проверка без подсказок. Ничего не запоминается и не " +
                    "двигается — это измерение, а не занятие.",
                items = items,
                isReview = true,
                checkup = true,
                shownAt = System.currentTimeMillis(),
                glossary = Glossary()
            )
        }
    }

    /** Когда начат нынешний срез — чтобы записать, сколько он занял. */
    private var checkupStartedAt: Long = 0L

    fun startReview() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val total = dao.dueCount(now, VocabRepository.LESSON_ID)
            val due = dao.dueCards(now, REVIEW_LIMIT, VocabRepository.LESSON_ID)
            val byId = repo.exercisesIn(due.map { it.lessonId })
            // Вперемешку по урокам: подряд идущие задания одного урока читаются
            // как «опять седьмой урок» — по жалобе владельца.
            val items = spread(
                due.mapNotNull { card ->
                    byId[card.exerciseId]?.let { (lessonId, ex) -> SessionItem(lessonId, ex) }
                }
            ) { it.lessonId }
            if (items.isEmpty()) {
                refreshHome()
                return@launch
            }
            _session.value = SessionState(
                title = "Повторение",
                // Про остаток говорим прямо, иначе счётчик на главном не сходился бы
                // с длиной сессии и выглядел бы поломкой.
                note = if (total > items.size) {
                    "Просрочено карточек: $total. В этот подход взяты $REVIEW_LIMIT самых старых, " +
                        "остальные вернутся в следующий раз."
                } else {
                    ""
                },
                items = items,
                isReview = true,
                shownAt = System.currentTimeMillis(),
                glossary = repo.glossary()
            )
            guardNetwork(items)
        }
    }

    /** Свободные переводы без сети не проверить — предупреждаем на входе. */
    private fun guardNetwork(items: List<SessionItem>) {
        val needsNet = items.any { it.exercise.needsModelCheck }
        if (needsNet && !isOnline()) {
            _session.value = _session.value?.copy(
                phase = Phase.Blocked("Нет интернета. В уроке есть свободные переводы — их проверяет Claude, офлайн они не засчитаются.")
            )
        }
    }

    fun exitSession() {
        // Бесконечный заход кончается выходом, а не последней карточкой, —
        // значит здесь и засчитывается занятие, и здесь же повод для
        // заставки, если норма дня набралась на перевёртышах.
        val state = _session.value
        if (state != null && state.endless && !state.finished && state.index > 0) {
            viewModelScope.launch {
                bump(sessions = 1)
                maybeCelebrate(state)
            }
        }
        _session.value = null
        autoSaveProgress()
        if (lessonsPending && _story.value == null) applyLessons() else refreshHome()
    }

    // --- Настройки ---

    fun openSettings() {
        viewModelScope.launch {
            val stats = cache.stats()
            _settings.value = SettingsState(
                complaintCount = complaints.count(),
                complaintsLeft = complaints.count(),
                issuesReady = issues.configured,
                filePath = complaints.file().absolutePath,
                versionName = BuildConfig.VERSION_NAME + " · уроки ${Content.version(ctx)}",
                versionCode = BuildConfig.VERSION_CODE,
                progressFolder = progress.folderLabel(),
                progressLocal = progress.localFile().absolutePath,
                progressLastSave = progress.lastSave(),
                progressLocalExists = progress.localFile().exists(),
                dailyMinutes = pace.minutes,
                cacheEnabled = cache.enabled,
                cacheCount = cache.count(),
                cacheHits = stats.hits,
                cacheAsked = stats.asked,
                diagOn = Trace.enabled,
                diagRecords = Trace.count(),
                tuningFetched = Config.lastFetch
            )
        }
    }

    fun closeSettings() {
        _settings.value = null
    }

    fun useVerdictCache(enabled: Boolean) {
        cache.enabled = enabled
        _settings.value = _settings.value?.copy(
            cacheEnabled = enabled,
            notice = if (enabled) {
                "Засчитанные ответы снова запоминаются."
            } else {
                "Каждый ответ теперь проверяется заново. Запомненное осталось на месте."
            }
        )
    }

    fun clearVerdictCache() {
        viewModelScope.launch {
            val had = cache.clear()
            _settings.value = _settings.value?.copy(
                cacheCount = 0,
                cacheHits = 0,
                cacheAsked = 0,
                notice = if (had > 0) {
                    "Забыто ответов: $had. Счёт начат заново."
                } else {
                    "Забывать нечего."
                }
            )
        }
    }

    /**
     * Копия отчёта под именем с ярлыком устройства и меткой UTC — её и отдаёт
     * в share экран настроек. Интент собирается там: для него нужен Context
     * активности, а не приложения.
     */
    /**
     * Отправить накопленные жалобы в issues.
     *
     * Зовётся сама — после каждой жалобы и при запуске приложения, — и руками
     * из настроек. Без токена не делает ничего: жалобы просто копятся в файле,
     * и это не поломка, а работа вхолостую.
     *
     * [loud] отличает ручной запуск от автоматического. Молча уведомлять не о
     * чем: отправка идёт фоном и человека не касается. А на нажатие кнопки
     * ответить нужно всегда, даже если ответ — «отправлять нечего».
     */
    fun sendComplaints(loud: Boolean = false) {
        if (!issues.configured) {
            if (loud) _notice.value = "Токен GitHub не задан — жалобы копятся в файле."
            return
        }
        viewModelScope.launch {
            val result = Trace.span("сеть: отправка жалоб") {
                complaints.flush { complaint, raw ->
                    // Номер заведённой issue до сих пор выбрасывался, а он и
                    // есть всё, что нужно, чтобы потом сказать «твою жалобу
                    // разобрали»: телефон помнит только свои.
                    issues.create(complaint, raw, device, person)
                        .onSuccess { Replies.remember(ctx, it) }
                }
            }
            _settings.value = _settings.value?.copy(
                complaintCount = result.left,
                complaintsLeft = result.left,
                complaintsError = result.error
            )
            val text = when {
                result.sent > 0 && result.left == 0 -> "Отправлено в GitHub: ${result.sent}."
                result.sent > 0 -> "Отправлено ${result.sent}, осталось ${result.left}."
                result.error != null -> "Не отправилось: ${result.error}"
                loud -> "Отправлять нечего."
                else -> null
            }
            if (text != null && (loud || result.sent > 0)) _notice.value = text
        }
    }


    // --- Истории ---

    /**
     * Открывает историю с того места, где её бросили.
     *
     * Дочитанную открываем с начала: возвращаться к ней имеет смысл только чтобы
     * перечитать целиком, а «продолжить с конца» — это пустой экран.
     */
    /**
     * Открыть историю.
     *
     * [fromStart] — с первой фразы, а не с места, где бросили. Так открывает
     * ежедневное задание: по жалобе владельца («любая история в ежедневных
     * заданиях всегда должна начинаться сначала») — история, начатая с середины,
     * непонятна, а трёх отрезков в день не хватает, чтобы помнить прошлые.
     * На вкладке «Истории» продолжение с места осталось: там текст дочитывают.
     *
     * Прогресс от такого перечитывания не теряется — `saveStory` не опускает
     * счётчик, — но и не растёт, поэтому ежедневное задание берёт следующую
     * историю только когда её дочитают руками.
     */
    fun openStory(id: String, mode: StoryMode, fromStart: Boolean = false) {
        viewModelScope.launch {
            // Перевод проверяет модель, и без сети история встала бы на первом
            // же отрезке. Предупреждаем на входе — как с уроками (guardNetwork).
            if (mode == StoryMode.Translate && !isOnline()) {
                _notice.value =
                    "Нет интернета. Перевод вслух проверяет Claude — офлайн он не засчитается."
                return@launch
            }
            // Файл истории может не читаться — не тот путь, битый JSON. Ронять
            // из-за этого приложение нельзя: assets правятся чаще, чем код.
            val story = runCatching { repo.story(id) }.getOrNull()
            if (story == null) {
                _notice.value = "Историю не открыть — файл не читается"
                return@launch
            }
            val done = if (fromStart) 0 else dao.story(id, mode.key)?.chunksDone ?: 0
            storyClock = System.currentTimeMillis()
            _story.value = StoryState(
                id = story.id,
                title = story.title,
                chunks = story.chunks,
                speaker = story.speaker,
                intro = story.intro,
                mode = mode,
                // Режим носителя — только для чтения вслух: на слух и в
                // переводе записывать нечего, там говорит приложение или
                // думает ученик.
                native = mode == StoryMode.Read && VoiceRecorder.isOn(ctx),
                index = if (done >= story.chunks.size) 0 else done,
                glossaryMe = runCatching { repo.glossary().me }.getOrDefault(emptyMap())
            )
        }
    }

    fun closeStory() {
        storyClock = 0L
        _story.value = null
        autoSaveProgress()
        if (lessonsPending && _session.value == null) applyLessons() else refreshHome()
        // История — тоже занятие, и время с неё идёт в тот же дневной счёт.
        // Заставка показывается при выходе, а не посреди чтения: костёр
        // во весь экран поверх недочитанной фразы — это помеха, а не награда.
        viewModelScope.launch { maybeCelebrate(null) }
    }

    fun restartStory() {
        val state = _story.value ?: return
        _story.value = state.copy(
            index = 0, attempts = 0, heard = "", note = "",
            revealed = false, checking = false, passed = false,
            run = state.run + 1
        )
    }

    /**
     * Разбор того, что человек произнёс.
     *
     * Чтение и повтор на слух проверяются на месте — долей слов, прозвучавших
     * по порядку: дословного совпадения движок не даёт. Перевод проверяет
     * модель: одну мысль выражают по-разному, и сравнение строк тут просто врёт.
     *
     * Показанный после неудач текст снова проверяется на месте, в любом режиме:
     * задача с этого момента не «переведи» и не «расслышь», а «произнеси»,
     * и сеть для неё не нужна.
     */
    fun submitChunk(heard: String) {
        val state = _story.value ?: return
        val chunk = state.chunks.getOrNull(state.index) ?: return
        if (storyClock > 0L) {
            // Простой вычитается и тут: жалоба 116 была про урок **и историю**
            // разом — «если урок или стория просто открыты и ничего не
            // происходит секунд 10». У историй свой отсчёт, значит и вычитать
            // надо отдельно.
            val spent = (System.currentTimeMillis() - storyClock) / 1000.0 -
                Touch.idleSince(storyClock)
            val seconds = pace.spend(spent.coerceAtLeast(0.0))
            if (seconds > 0) viewModelScope.launch { bump(storySeconds = seconds) }
        }
        storyClock = System.currentTimeMillis()
        if (state.mode == StoryMode.Translate && !state.revealed) {
            gradeTranslation(state, chunk, heard)
        } else {
            gradeReading(state, chunk.sr, heard)
        }
    }

    private fun gradeReading(state: StoryState, text: String, heard: String) {
        val score = LocalCheck.readingScore(heard, text)
        if (score.passed) {
            // Отрезок сдан — но дальше идём по кнопке, а не сами.
            //
            // Сначала это касалось только чтения на слух (жалоба 83), а чтение
            // вслух оставили как было: там следующий шаг — микрофон, а не чужая
            // речь. Довод оказался неполным. На длинных сказках (1.94) владелец
            // увидел то же самое и при чтении: отрезок сдан, экран уезжает к
            // следующему, а перевод только что прочитанного остаётся «как бы за
            // кадром». Перевод — награда за отрезок, и показывать её в момент,
            // когда внимание уже переехало, значит не показывать вовсе.
            //
            // После подсказки (`revealed`) кнопки нет: там человек уже всё
            // увидел, и задерживать его второй раз незачем.
            if (!state.revealed) {
                countChunk()
                _story.value = state.copy(
                    passed = true, revealed = true, heard = heard, note = ""
                )
                return
            }
            advance(state)
            return
        }
        val attempts = state.attempts + 1
        _story.value = state.copy(
            attempts = attempts,
            heard = heard,
            note = "Совпало слов: ${score.matched} из ${score.total}. Ещё раз.",
            // На слух отрезок не бесконечен: не разобрал за три захода — текст
            // открывается, и дальше это обычное чтение вслух.
            revealed = state.revealed ||
                (state.mode == StoryMode.Listen && attempts >= ATTEMPTS_BEFORE_REVEAL)
        )
    }

    /**
     * Устный перевод отрезка: сперва своя сверка, потом модель.
     *
     * Если сказанное после свёртки диакритики и иекавицы совпало с эталоном
     * дословно, спрашивать не о чем — это он и есть. Модель нужна там, где
     * перевод другой: свой порядок слов, синоним, иная конструкция.
     *
     * Появилось по жалобе: сербское `još uvek` при черногорском эталоне
     * `još uvijek` модель однажды не засчитала, хотя промпт прямо велит
     * засчитывать экавицу. Промпт — просьба, а `LocalCheck.matchesSpoken` —
     * правило, и там, где правила достаточно, просить незачем. Заодно такой
     * отрезок проходится без сети и без денег.
     */
    private fun gradeTranslation(state: StoryState, chunk: StoryChunk, heard: String) {
        if (LocalCheck.matchesSpoken(heard, chunk.sr)) {
            advance(state)
            return
        }
        _story.value = state.copy(checking = true, heard = heard, note = "")
        viewModelScope.launch {
            val result = checker.checkSpoken(
                task = chunk.ru,
                reference = chunk.sr,
                heard = heard
            )
            // Пока ждали вердикт, историю могли закрыть или уйти с отрезка —
            // тогда он уже ни о чём.
            val now = _story.value ?: return@launch
            if (now.id != state.id || now.index != state.index) return@launch

            when (result) {
                is CheckResult.Ok ->
                    if (result.verdict.correct) {
                        advance(now)
                    } else {
                        val attempts = now.attempts + 1
                        _story.value = now.copy(
                            checking = false,
                            attempts = attempts,
                            note = result.verdict.feedback.ifBlank { "Не то. Попробуй иначе." },
                            revealed = attempts >= ATTEMPTS_BEFORE_REVEAL
                        )
                    }

                // Не ошибка ученика: попытку не засчитываем. Иначе оборванная
                // связь через три отрезка открыла бы ответ за него.
                is CheckResult.Failed -> _story.value = now.copy(
                    checking = false,
                    note = "Не удалось проверить: ${result.message}"
                )
            }
        }
    }

    /**
     * Открыть текст отрезка по просьбе.
     *
     * До 1.35 текст открывался только после трёх неудач подряд, и в режиме «на
     * слух» это оказалось ловушкой: «ничего не расслышал» за неудачу не
     * считается — и правильно, это не ошибка чтения, — но если движок молчит
     * раз за разом, счётчик стоит на нуле, текст не открывается, а выхода из
     * отрезка в этом режиме нет вовсе. Владелец так и застрял на фразе.
     *
     * Поэтому открыть можно самому, нажав на любую плашку. Попытку это не
     * тратит и ошибкой не считается: отрезок просто становится чтением вслух,
     * ровно как после трёх неудач.
     */
    fun revealChunk() {
        val state = _story.value ?: return
        if (state.revealed) return
        _story.value = state.copy(revealed = true)
    }

    /** Отрезок взят — или оставлен: движок ошибается сам по себе, упираться некуда. */
    fun skipChunk() {
        // Оставленный отрезок в счёт прочитанного не идёт: его не прочли.
        advance(_story.value ?: return, passed = false)
    }

    /**
     * Дальше по истории в режиме носителя.
     *
     * Отдельный путь, а не `advance(passed = false)`, и это важнее, чем
     * кажется: тот всё же трогает `saveStory`, то есть двигал бы прогресс
     * ученика по истории, которую читал посторонний человек. Здесь не
     * записывается **ничего** — ни день, ни отрезок, ни то, докуда дошли.
     */
    fun nextChunkNative() {
        val state = _story.value ?: return
        _story.value = state.copy(
            index = state.index + 1, attempts = 0, heard = "", note = "",
            revealed = false, checking = false, passed = false
        )
    }

    /** Сданный отрезок уже сдан — кнопка «Продолжить» ждёт человека, а не зачёта. */
    fun continueChunk() {
        val state = _story.value ?: return
        if (!state.passed) return
        advance(state)
    }

    private fun countChunk() = viewModelScope.launch { bump(chunks = 1) }

    private fun advance(state: StoryState, passed: Boolean = true) {
        // Отрезок, дожидавшийся кнопки, посчитан в момент сдачи: засчитывать
        // его второй раз по нажатию значило бы удваивать статистику дня.
        if (passed && !state.passed) countChunk()
        val next = state.index + 1
        _story.value = state.copy(
            index = next, attempts = 0, heard = "", note = "",
            revealed = false, checking = false, passed = false
        )
        saveStory(state.id, state.mode, next, next >= state.chunks.size)
    }

    /**
     * Запомнить, докуда дошли.
     *
     * Счётчик **не опускается**: ежедневное задание открывает историю с начала,
     * и без этого правила три отрезка в занятии стирали бы девять, прочитанных
     * вчера с вкладки. Отметка о том, что дочитано, тоже не снимается.
     */
    private fun saveStory(id: String, mode: StoryMode, done: Int, finished: Boolean) {
        viewModelScope.launch {
            val was = dao.story(id, mode.key)
            dao.upsertStory(
                StoryProgressEntity(
                    storyId = id,
                    mode = mode.key,
                    chunksDone = maxOf(done, was?.chunksDone ?: 0),
                    finishedAt = when {
                        finished -> System.currentTimeMillis()
                        else -> was?.finishedAt ?: 0L
                    }
                )
            )
        }
    }

    // --- Копия прогресса ---

    /**
     * Запоминает выбранную папку и сразу же кладёт туда копию: иначе непонятно,
     * сработало ли, до самого конца первой сессии.
     */
    fun useProgressFolder(uri: Uri) {
        viewModelScope.launch {
            val taken = runCatching { progress.rememberFolder(uri) }.isSuccess
            val r = progress.save(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
            _settings.value = _settings.value?.copy(
                progressFolder = progress.folderLabel(),
                progressLastSave = progress.lastSave(),
                progressLocalExists = progress.localFile().exists(),
                notice = when {
                    !taken -> "Эта папка не даёт постоянного доступа. Выбери другую — " +
                        "копия на телефоне всё равно пишется."
                    r.folder == true -> "Папка выбрана, копия записана. Карточек: ${r.cards}."
                    else -> "Папка выбрана, но записать в неё не вышло: ${r.error.orEmpty()}. " +
                        "Копия на телефоне сохранена."
                }
            )
        }
    }

    fun forgetProgressFolder() {
        progress.forgetFolder()
        _settings.value = _settings.value?.copy(
            progressFolder = null,
            notice = "Папка забыта, копия больше не пишется."
        )
    }

    fun saveProgressNow() {
        viewModelScope.launch {
            val r = progress.save(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
            _settings.value = _settings.value?.copy(
                progressLastSave = progress.lastSave(),
                progressLocalExists = progress.localFile().exists(),
                notice = when {
                    r.folder == true -> "Копия обновлена в папке и на телефоне. Карточек: ${r.cards}."
                    r.folder == false -> "В папку не вышло: ${r.error.orEmpty()}. " +
                        "На телефоне копия обновлена, карточек: ${r.cards}."
                    r.local -> "Копия на телефоне обновлена. Карточек: ${r.cards}. " +
                        "Папка не выбрана — удаление приложения её унесёт."
                    else -> "Сохранить не удалось вообще никуда."
                }
            )
        }
    }

    /** Восстановление из копии на телефоне — когда папки нет или она отвалилась. */
    fun restoreLocalProgress() {
        viewModelScope.launch {
            val result = progress.restoreLocal()
            _settings.value = _settings.value?.copy(
                notice = if (result == null) {
                    "Копии на телефоне нет или её не разобрать."
                } else {
                    "Из копии на телефоне влито карточек: ${result.first}, уроков: ${result.second}."
                }
            )
            refreshHome()
        }
    }

    /** Ручное сохранение в произвольный файл — на случай, когда папки нет. */
    fun saveProgressTo(uri: Uri) {
        viewModelScope.launch {
            val saved = progress.saveTo(uri, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
            _settings.value = _settings.value?.copy(
                notice = if (saved != null) "Сохранено. Карточек: $saved." else "Сохранить не вышло."
            )
        }
    }

    fun restoreProgress(uri: Uri) {
        viewModelScope.launch {
            val result = progress.restoreFrom(uri)
            _settings.value = _settings.value?.copy(
                notice = if (result == null) {
                    "Файл не разобрать — это точно копия прогресса?"
                } else {
                    "Влито карточек: ${result.first}, уроков: ${result.second}."
                }
            )
            refreshHome()
        }
    }

    /**
     * Копия после каждой сессии, молча: лезть с сообщением посреди занятий незачем.
     *
     * Идёт всегда, даже когда папка не выбрана: копия на телефоне не требует ничего
     * и пишется при любом раскладе. Чем кончилось, видно в настройках строкой
     * «последняя копия» — так неудача не остаётся незамеченной навсегда.
     */
    private fun autoSaveProgress() {
        viewModelScope.launch {
            Trace.span("диск: копия прогресса") {
                progress.save(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
            }
        }
    }

    // --- Диагностика подвисаний ---

    /**
     * Включить или выключить запись задержек.
     *
     * Выключение стирает и накопленное: диагностику выключают, когда она больше
     * не нужна, и держать после этого недосказанный отчёт незачем.
     */
    fun setDiagnostics(on: Boolean) {
        Trace.setEnabled(ctx, on)
        if (!on) Trace.clear(ctx)
        _settings.value = _settings.value?.copy(
            diagOn = on,
            diagRecords = if (on) Trace.count() else 0
        )
    }

    /**
     * Отправить отчёт в issue с меткой «диагностика».
     *
     * `auto = true` — это заход при запуске: молча и только если отчёт созрел
     * (окно вышло или записей набралось больше предела). По кнопке (`false`)
     * отправляется что есть, и о результате говорится вслух.
     *
     * Память сбрасывается в файл перед отправкой только по кнопке. При запуске
     * — наоборот, нельзя: нынешний запуск ещё не кончился, и в отчёт попала бы
     * половина трассы ровно того, что мы ловим.
     */
    /**
     * Отправить журнал прохождений, когда созреет.
     *
     * Галочки у него нет намеренно (см. [Journal]): выключенный журнал молчал
     * бы неотличимо от «никто не открывал», а это худший вид ошибки в приборе.
     */
    /**
     * Оценка задания: `1` лайк, `-1` дизлайк, `0` — выбор сняли.
     *
     * **Ничего не делает, только пишет** — решение владельца. Ни откладывания,
     * ни жалобы, ни правки расписания: выводы делаются потом, при разборе
     * журнала.
     *
     * Зачем это, если жалоба уже есть: жалоба стоит усилия — открыть диалог,
     * выбрать категорию, написать текст, — и поэтому её пишут, только когда
     * достало. Оценка стоит одного касания и ловит то раздражение, которое до
     * жалобы никогда бы не доросло. И наоборот: **положительного сигнала у
     * нас не было вовсе**, единственным было отсутствие жалобы, а оно тихое.
     *
     * Читать дизлайк надо как «посмотри сюда», а не как приговор: что именно
     * чинить, он не говорит — для этого у жалобы есть категория.
     */
    fun rateCurrent(rate: Int) {
        val state = _session.value ?: return
        val item = state.items.getOrNull(state.index) ?: return
        val vocab = item.lessonId == VocabRepository.LESSON_ID
        Journal.rate(
            ctx,
            unit = if (vocab) Journal.VOCAB else item.lessonId,
            kind = item.exercise.typeName,
            rate = rate,
            who = who
        )
    }

    fun sendJournal() {
        viewModelScope.launch {
            if (!Journal.due(ctx)) return@launch
            val report = Journal.report(ctx, device) ?: return@launch
            if (!issues.configured) return@launch
            issues.journal(report.title, report.body, person)
                .onSuccess { Journal.clear(ctx) }
        }
    }

    fun sendDiagnostics(auto: Boolean = false) {
        if (!Trace.enabled && auto) return
        viewModelScope.launch {
            if (!auto) Trace.park(ctx)
            if (auto && !Trace.due(ctx)) return@launch
            val report = Trace.report(ctx, device)
            if (report == null) {
                if (!auto) _notice.value = "Диагностика: отправлять нечего."
                return@launch
            }
            if (!issues.configured) {
                if (!auto) _notice.value = "Токен GitHub не задан — отчёт остался в файле."
                return@launch
            }
            issues.diagnostics(report.title, report.body, person)
                .onSuccess {
                    // Стираем только после удачной отправки: неудачный отчёт
                    // дороже места, которое он занимает.
                    Trace.clear(ctx)
                    _settings.value = _settings.value?.copy(diagRecords = 0)
                    if (!auto) _notice.value = "Диагностика отправлена: issue №$it."
                }
                .onFailure { if (!auto) _notice.value = "Не отправилось: ${it.message}" }
        }
    }

    /**
     * Сбросить накопленное на диск — при уходе с экрана.
     *
     * Процесс могут убить в любой момент, а трасса запуска нужна целиком, и
     * дописывается она уже после того, как запуск кончился.
     */
    fun parkDiagnostics() {
        if (!Trace.enabled) return
        viewModelScope.launch { Trace.park(ctx) }
    }

    // --- Жалоба не про задание ---

    /**
     * Свободная жалоба из кнопки рядом с шестерёнкой: доступна в любой момент.
     *
     * В отличие от [complain] не трогает ни SRS, ни [SessionState.complaintFiled] —
     * запись ничего не говорит о текущем задании, поэтому и откатывать нечего,
     * а урок продолжается с того же места.
     *
     * Если жалоба написана посреди урока, задание всё-таки запоминается — как
     * место, где это случилось. Путать его с предметом жалобы не даёт причина
     * [NOTE_REASON].
     */
    /**
     * Идея — «сделать бы», а не «сломано».
     *
     * Тем же путём, что заметка: файл как очередь, потом issue. Отличается
     * только код причины, из него берётся метка. Разводить их по разным
     * механизмам незачем — а вот метку человек должен поставить в момент
     * записи, задним числом по тексту её не восстановить.
     */
    /**
     * Идея, подслушанная фраза или своя — вид выбирают в самом диалоге.
     *
     * Разными кодами причины, а не полем: код проходит весь путь до метки на
     * issue сам, ничего по дороге не дописывая. Приходит он сюда **готовым
     * кодом, а не номером вида**: номер значил бы, что модель обязана знать
     * порядок пунктов в выпадашке, и перестановка пунктов молча переклеила бы
     * метки на новых записях.
     *
     * Незнакомый код записывается обычной идеей, а не отбрасывается: положить
     * запись не в ту стопку лучше, чем потерять.
     */
    fun addIdea(text: String, reason: String = IDEA_REASON) = when (reason) {
        PHRASE_REASON -> addRemark(text, PHRASE_REASON, "Фраза записана")
        MY_PHRASE_REASON -> addRemark(text, MY_PHRASE_REASON, "Фраза записана")
        else -> addRemark(text, IDEA_REASON, "Идея записана")
    }

    fun addNote(text: String) = addRemark(text, NOTE_REASON, "Жалоба записана")

    private fun addRemark(text: String, reason: String, said: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        val item = _session.value?.let { it.items[it.index] }
        val openStory = _story.value

        viewModelScope.launch {
            complaints.append(
                Complaint(
                    ts = complaints.now(),
                    exerciseId = item?.exercise?.id.orEmpty(),
                    lessonId = item?.lessonId ?: openStory?.id.orEmpty(),
                    type = item?.exercise?.typeName
                        ?: openStory?.let { "story-" + it.mode.key }.orEmpty(),
                    reason = reason,
                    note = body,
                    versionCode = BuildConfig.VERSION_CODE,
                    versionName = BuildConfig.VERSION_NAME
                )
            )
            // Сообщаем после записи, а не по нажатию: иначе подтверждение соврало бы,
            // если внешняя память вдруг недоступна.
            _notice.value = said
            sendComplaints()
        }
    }

    fun clearNotice() {
        _notice.value = null
    }

    // --- Проверка ответов ---

    fun submitText(answer: String) {
        val state = _session.value ?: return
        val ex = state.current
        if (answer.isBlank() || checking) return
        lastAnswer = answer

        when (ex) {
            is Exercise.TranslateToTarget -> checkWithModel(ex.prompt, ex.reference, answer)
            is Exercise.TranslateToNative ->
                checkWithModel(ex.prompt, ex.reference, answer, toNative = true)
            is Exercise.Form -> localResult(
                LocalCheck.matchesTyped(answer, ex.answer),
                withReflexNote(answer, ex.answer, ex.explanation),
                ex.answer,
                answer
            )
            // У обратного перевода эталон — словарная статья с синонимами,
            // и точное совпадение строки тут не годится.
            is Exercise.Word -> localResult(
                if (ex.native) LocalCheck.matchesGloss(answer, ex.answer)
                else LocalCheck.matchesTyped(answer, ex.answer) ||
                    ex.also.any { LocalCheck.matchesTyped(answer, it) },
                if (ex.native) ex.explanation
                else withReflexNote(answer, ex.answer, ex.explanation),
                ex.answer,
                answer
            )
            // Перевёртыш сверяется **строго** (4.23, владелец: «принимает
            // неправильные результаты… но только там»): сказанное должно
            // совпасть с эталоном слово в слово (`matchesSpoken`), без
            // скидки на знак и без лишних слов.
            //
            // Скидки `spokenScore` придуманы для фраз, и на одном слове они
            // врут в обе стороны. Знак разницы — это `kući` против `kuću`,
            // то есть ровно та ошибка, которую перевёртыш форм и ловит. А
            // наибольшая общая подпоследовательность засчитывала эталон,
            // найденный **где угодно** в сказанном: перечислил три слова
            // наугад — одно совпало — «верно».
            //
            // Прощается только то, чего движок распознавания не отдаёт вовсе
            // или отдаёт по-своему: диакритика, регистр, экавица, числа
            // цифрами. Промах по осечке движка лечится тремя заходами.
            //
            // Варианты перебираются все: «дочь» — и `ćerka`, и `kći`, а у
            // прилагательного законны обе формы (`nov`/`novi`). У формы
            // годится и вся рамка целиком — «Vidim kuću», а не только
            // «kuću»: ради связки со словом-хозяином она и показана.
            is Exercise.Card -> {
                val filled = if (ex.form && ex.frame.contains("___")) {
                    listOf(ex.frame.replace("___", ex.answer))
                } else {
                    emptyList()
                }
                spokenResult(
                    (listOf(ex.answer) + ex.also + filled).any {
                        LocalCheck.matchesSpoken(answer, it)
                    },
                    ex.answer,
                    answer
                )
            }
            is Exercise.Listening -> localResult(
                LocalCheck.matchesTyped(answer, ex.audioText),
                withReflexNote(answer, ex.audioText, ex.translation),
                ex.audioText,
                answer
            )
            is Exercise.Choice -> localResult(
                LocalCheck.matches(answer, ex.answer),
                ex.explanation,
                ex.answer,
                answer
            )
            is Exercise.WordBank -> localResult(
                LocalCheck.matches(answer, ex.answer) || ex.also.any { LocalCheck.matches(answer, it) },
                ex.explanation,
                ex.answer,
                answer
            )
            // Распознанное показывается отдельной строкой «Услышано», в note дублировать не нужно.
            is Exercise.Speaking -> spokenResult(
                LocalCheck.spokenScore(answer, ex.phrase).passed,
                ex.phrase,
                answer
            )
            is Exercise.Repeat -> spokenResult(
                LocalCheck.spokenScore(answer, ex.phrase).passed,
                ex.phrase,
                answer
            )
            // Экран пар строкой не отвечает: у него свой путь, submitMatch.
            // Ветка нужна компилятору, а её пустота — напоминание, что второго
            // способа ответить у этого задания нет.
            is Exercise.Match -> Unit
            // У таблицы свой путь: ответов несколько, и приходят они списком.
            is Exercise.Table -> Unit
            // У пропусков тоже: submitGaps.
            is Exercise.Gaps -> Unit
            is Exercise.Reading -> {
                val score = LocalCheck.readingScore(answer, ex.text)
                localResult(
                    score.passed,
                    "Совпало слов: ${score.matched} из ${score.total}.",
                    ex.text,
                    answer
                )
            }
        }
    }

    /**
     * Вердикт по экрану пар: одно задание, пять карточек.
     *
     * [wrong] — карточки, замешанные хоть в одной неверной паре. Верным
     * считается сложенное **с первой попытки**: собрать экран до конца всё
     * равно придётся, и без этого различия любой экран засчитывался бы целиком.
     *
     * Записывается это всегда как тренировка вне расписания
     * ([Scheduler.practice]) — даже в обычной сессии, и это осознанно. Выбрать
     * слово из пяти, когда ответ тут же на экране, легче, чем вспомнить его с
     * нуля; двигать по такому ответу интервал значило бы отложить слово на
     * месяц по узнаванию с подсказкой. В счёт встреч оно при этом идёт: десять
     * встреч, после которых слово считается выученным, — это встречи, а не
     * непременно припоминания. Промах же считается полноценным лапсом:
     * перепутал — значит слово шаткое.
     *
     * Промахом помечаются **оба** слова неверной пары. Перепутать можно только
     * два слова сразу, и какое из них человек не знал, экран не говорит.
     *
     * Карточку до ответа ([cardBeforeAnswer]) здесь не запоминаем: жалоба
     * откатывает одну карточку, а их тут пять, и какую из них имели в виду,
     * жалоба не сообщает. Поле обнуляется, чтобы жалоба на экран пар не
     * откатила заодно предыдущее задание.
     */
    /**
     * Заполненная парадигма: ответов несколько, карточка одна.
     *
     * Одна намеренно. Раньше карточка `decl` спрашивала по ячейке за раз, и
     * знание «как склоняется это слово» было размазано по месяцу; теперь тот
     * же вопрос задаётся целиком. Долг повторений от этого не вырос ни на
     * одну карточку — поменялся вопрос, а не их число.
     *
     * Показ (`ask = false`) ответом не является: «Понятно» — это знакомство,
     * как экран пар для слов. Засчитывается верным всегда, потому что
     * ошибиться там нечем, и следующая встреча будет уже спросом.
     */
    fun submitParadigm(answers: List<String>) {
        val state = _session.value ?: return
        if (state.current is Exercise.Gaps) return submitGaps(answers)
        val ex = state.current as? Exercise.Table ?: return
        if (state.phase != Phase.Input) return

        val missed = if (!ex.ask) emptyList() else ex.cells.filterIndexed { i, cell ->
            !LocalCheck.matchesTyped(answers.getOrElse(i) { "" }, cell.form)
        }
        // У показа ответа нет вовсе, и класть туда «, , , » нельзя: строка
        // уходит в жалобу как «что человек написал».
        lastAnswer = if (ex.ask) answers.joinToString(", ").trim() else ""
        localResult(
            correct = missed.isEmpty(),
            note = when {
                !ex.ask -> ""
                missed.isEmpty() -> "Вся таблица верно."
                else -> missed.joinToString(", ", prefix = "Не сошлось: ") { it.label }
            },
            // Эталон показываем только при промахе и только целиком: система
            // и есть таблица, а одна строчка про одну ячейку её не покажет.
            expected = if (ex.ask && missed.isNotEmpty()) {
                ex.cells.joinToString("\n") { "${it.label} — ${it.form}" }
            } else {
                ""
            },
            answer = if (ex.ask) lastAnswer else ""
        )
    }

    /**
     * Ответ на столбец с пропусками: слова по всем пропускам подряд.
     *
     * Сверка строгая, как у `word_bank`: слово выбирают из показанных, и
     * `spavao` против `spavala` — ровно то, что задание спрашивает. Строка
     * засчитана, если сошлись все её пропуски; задание — если все строки.
     */
    private fun submitGaps(words: List<String>) {
        val state = _session.value ?: return
        val ex = state.current as? Exercise.Gaps ?: return
        if (state.phase != Phase.Input) return
        var at = 0
        val wrong = ex.rows.mapIndexedNotNull { i, row ->
            val got = words.drop(at).take(row.answers.size)
            at += row.answers.size
            val ok = got.size == row.answers.size &&
                got.zip(row.answers).all { (a, b) -> LocalCheck.matches(a, b) }
            if (ok) null else i + 1
        }
        lastAnswer = words.joinToString(" ")
        localResult(
            correct = wrong.isEmpty(),
            note = listOfNotNull(
                if (wrong.isEmpty()) null else wrong.joinToString(", ", prefix = "Не сошлось в строке ") { "$it" } + ".",
                ex.explanation.ifBlank { null }
            ).joinToString(" "),
            expected = if (wrong.isEmpty()) "" else ex.filled.joinToString("\n"),
            answer = lastAnswer
        )
    }

    /**
     * Человек открыл подсказку к условию (`Choice.hint`).
     *
     * Помнится id задания, а не флаг в состоянии сессии: флаг пришлось бы
     * сбрасывать во всех местах, где показывается следующее задание, а id
     * сравнивается с текущим и устаревает сам.
     */
    fun peekCurrent() {
        peekedId = _session.value?.current?.id
    }

    private var peekedId: String? = null

    fun submitMatch(wrong: Set<String>) {
        val state = _session.value ?: return
        val ex = state.current as? Exercise.Match ?: return
        if (state.phase != Phase.Input) return

        // Пары из файла урока (Катина сборка) — одно задание урока со своей
        // карточкой, как любое другое: record двигает его SRS, время и счёт.
        // Словарный путь ниже для них не годится — он заводит карточки слов.
        if (ex.pairs.all { it.cardId.startsWith(ex.id + ".") }) {
            val missed = ex.pairs.filter { it.cardId in wrong }
            lastAnswer = ""
            localResult(
                correct = missed.isEmpty(),
                note = if (missed.isEmpty()) "Все пары с первой попытки."
                else missed.joinToString(", ", prefix = "Перепутано: ") { it.me },
                expected = "",
                answer = ""
            )
            return
        }

        val seconds = noteTime(state, ex)
        cardBeforeAnswer = null
        lastAnswer = ""

        val missedCount = ex.pairs.count { it.cardId in wrong }
        viewModelScope.launch {
            // Экран пар — одно задание в счёте, сколько бы слов на нём ни было:
            // иначе «ответов за день» мерило бы не работу, а её нарезку.
            bump(
                wordSeconds = seconds,
                answers = 1,
                correct = if (missedCount == 0) 1 else 0
            )
            val now = System.currentTimeMillis()
            ex.pairs.forEach { pair ->
                val ok = pair.cardId !in wrong
                val existing = dao.card(pair.cardId)
                dao.upsertCard(
                    existing?.let { Scheduler.practice(it, ok, now) }
                        ?: Scheduler.metCard(pair.cardId, VocabRepository.LESSON_ID, ok, now)
                )
            }
        }

        val missed = ex.pairs.filter { it.cardId in wrong }
        _session.value = state.copy(
            phase = Phase.Result(
                correct = missed.isEmpty(),
                feedback = buildString {
                    append("С первой попытки: ")
                    append(ex.pairs.size - missed.size)
                    append(" из ")
                    append(ex.pairs.size)
                    append(".")
                    if (missed.isNotEmpty()) {
                        append(missed.joinToString(", ", prefix = "\nПерепутано: ") { it.me })
                    }
                },
                better = "",
                // Эталона у экрана пар нет: он раскрыл себя сам, пока его
                // собирали, и строка «Правильно: …» повторяла бы экран.
                expected = "",
                answer = ""
            ),
            correct = state.correct + if (missed.isEmpty()) 1 else 0
        )
    }

    /**
     * Пропуск задания: показываем правильный ответ и отодвигаем карточку,
     * не трогая ease и счётчик повторений. Ошибкой не считается и в счёт урока
     * не идёт — см. [Scheduler.postpone].
     */
    /**
     * Отложить задание надолго и сразу подменить его нетронутым.
     *
     * По словам владельца: «надоело учить одни и те же слова, которые не
     * кажутся полезными для моей жизни прямо сейчас». Словарь набран по
     * частотному списку, а чужая частота — не своя: живущему у моря «снегопад»
     * не нужен ещё год, и каждая встреча с ним отнимает место у нужного.
     *
     * ## Подмена, а не пропуск
     *
     * Отложенное **заменяется на месте** заданием, которого человек ещё не
     * видел, — слово с нетронутой леммой или упражнение без карточки. Иначе
     * кнопка укорачивала бы занятие, и отложить десяток слов значило бы
     * отделаться половиной урока. Занятие остаётся той же длины, меняется
     * только его состав.
     *
     * ## Что именно прячется
     *
     * У словарной карточки — **лемма целиком**, все её карточки от значения до
     * особой формы, включая ещё не заведённые. Перечисляются они полностью, и
     * это не перестраховка: ступени слова предлагаются **по отсутствию
     * карточки**, так что спрятав только заведённое, мы открыли бы назавтра
     * склонение того же слова.
     *
     * У задания урока — оно само. Соседние задания того же урока не трогаются:
     * урок это связный кусок, и выкинуть из него всё по одному нажатию значит
     * отменить объяснение целиком.
     *
     * ## Чего это стоит
     *
     * Спрятанное задание урока получает карточку, а урок считается пройденным,
     * когда карточки есть у всех его заданий. Значит отложенное задание может
     * **закрыть урок раньше срока**, с меньшим счётом верных. Материал при
     * этом не теряется: карточка вернётся по расписанию через две недели.
     *
     * SRS не трогается ничем — ни лёгкость, ни счёт встреч, ни ошибки. Это не
     * «не знаю» и не «знаю», а «не сейчас».
     */
    fun snoozeCurrent() {
        val state = _session.value ?: return
        val item = state.items[state.index]
        val lemma = VocabRepository.lemmaOf(item.exercise.id)
        // Срез не двигает ничего — то же правило, что в record: ни дневного
        // бюджета, ни счёта дня. Слово при этом всё равно прячется: «отложить»
        // значит «мне это не нужно», и решить так человек вправе где угодно.
        val seconds = if (state.checkup) 0 else noteTime(state, item.exercise, measure = false)
        lastAnswer = ""

        viewModelScope.launch {
            val now = System.currentTimeMillis()
            // Время потрачено — в отчёт идёт; ответа не было — в счёт заданий
            // не идёт, как и у пропуска. В срезе не идёт никуда: см. выше.
            if (!state.checkup) {
                noteAnswer(item, dao.card(item.exercise.id), seconds, correct = null)
            }
            cardBeforeAnswer = null

            if (lemma != null) hideLemma(lemma, now) else hideExercise(item, now)

            // В срезе подмены нет вовсе, и это не упрощение. Выборка там
            // ровно тридцать слов, отобранных по полосам частоты, — тридцать
            // первое исказило бы замер. А главное, подменять было нечем:
            // срез карточек не заводит, `untouchedWord` берёт первое слово без
            // карточки, и на каждое нажатие приходило **одно и то же** слово.
            // Семнадцать «мочь» подряд вместо семнадцати разных вопросов.
            val fresh = when {
                state.checkup -> null
                // У форм подменять нечем: подходящее слово должно быть уже
                // выучено, а «первое без карточки» им не годится.
                (item.exercise as? Exercise.Card)?.form == true -> null
                lemma != null -> untouchedWord(item.exercise is Exercise.Card)
                else -> untouchedExercise(state, item)
            }
            _notice.value = when {
                lemma != null -> "«$lemma» отложено на ${Config.current.srs.snoozeDays} дн."
                else -> "Задание отложено на ${Config.current.srs.snoozeDays} дн."
            }

            // Остаток занятия про то же слово убираем: оно уже набрано в
            // сессию и вернулось бы через три задания. Пройденное не трогаем —
            // сдвинь мы индекс, занятие перескочило бы через соседа.
            val rest = state.items.filterIndexed { i, other ->
                i <= state.index || lemma == null ||
                    VocabRepository.lemmaOf(other.exercise.id) != lemma
            }.toMutableList()

            if (fresh != null) {
                rest[state.index] = fresh
                _session.value = state.copy(
                    items = rest,
                    phase = Phase.Input,
                    shownAt = System.currentTimeMillis(),
                    complaintFiled = false
                )
            } else {
                // Заменить нечем — всё пройдено или нет сети под свободный
                // перевод. Тогда просто идём дальше: общий путь сам знает, что
                // делать, когда заданий не осталось.
                _session.value = state.copy(items = rest)
                next()
            }
        }
    }

    /**
     * Спрятать лемму целиком: все карточки, какие она способна породить.
     *
     * Незаведённые заводятся сразу спрятанными — иначе отбор предложил бы
     * слово назавтра как новое, а у знакомого открыл бы следующую ступень.
     */
    private suspend fun hideLemma(lemma: String, now: Long) {
        val mine = dao.vocabCards(VocabRepository.LESSON_ID)
            .filter { VocabRepository.lemmaOf(it.exerciseId) == lemma }
        mine.forEach { dao.upsertCard(Scheduler.snooze(it, now)) }

        val have = mine.map { it.exerciseId }.toSet()
        val word = vocabRepo.load().words.firstOrNull { it.id == lemma }
        buildList {
            add(VocabRepository.cardId(lemma, VocabKind.Meaning))
            add(VocabRepository.cardId(lemma, VocabKind.Recall))
            if (word != null && word.hasForms) {
                add(VocabRepository.cardId(lemma, VocabKind.Pattern))
            }
            word?.odd?.forEach { add(VocabRepository.cardId(lemma, VocabKind.Odd, it)) }
        }.filter { it !in have }.forEach {
            dao.upsertCard(Scheduler.snoozedCard(it, VocabRepository.LESSON_ID, now))
        }
    }

    /** Спрятать одно задание урока. Соседей по уроку не трогаем. */
    private suspend fun hideExercise(item: SessionItem, now: Long) {
        val card = dao.card(item.exercise.id)
        dao.upsertCard(
            card?.let { Scheduler.snooze(it, now) }
                ?: Scheduler.snoozedCard(item.exercise.id, item.lessonId, now)
        )
    }

    /**
     * Слово, лемма которого ещё ни разу не тренировалась.
     *
     * Берётся самое частотное из таких — словарь лежит по убыванию частоты,
     * так что первое найденное и есть самое полезное. Отложенные слова сюда не
     * попадают сами собой: у них теперь есть карточки.
     */
    private suspend fun untouchedWord(flip: Boolean): SessionItem? {
        val file = vocabRepo.load()
        val byId = dao.vocabCards(VocabRepository.LESSON_ID).associateBy { it.exerciseId }
        val word = file.words.firstOrNull {
            !byId.containsKey(VocabRepository.cardId(it.id, VocabKind.Meaning))
        } ?: return null
        // Подмена обязана быть того же рода, что заход. Иначе посреди
        // перевёртышей, где отвечают голосом, вылезло бы поле ввода — и
        // человек, отложивший слово, получил бы в наказание другое занятие.
        val ex: Exercise =
            if (flip) file.flipFor(word)
            else file.exerciseFor(word, VocabKind.Meaning) ?: return null
        // Слово вводится по-настоящему, значит идёт в дневную норму: иначе
        // кнопка «отложить» стала бы способом получить сверх неё.
        vocabRepo.noteIntroduced(1)
        return SessionItem(VocabRepository.LESSON_ID, ex)
    }

    /**
     * Задание курса, которого человек ещё не видел.
     *
     * Сперва из того же урока — занятие не должно перескакивать на чужую тему
     * из-за одного нажатия, — потом по порядку курса.
     *
     * Свободные переводы без сети пропускаются: набор обязан собираться в
     * метро, и подменять задание на то, которое сразу упрётся в `Blocked`,
     * незачем.
     */
    private suspend fun untouchedExercise(state: SessionState, item: SessionItem): SessionItem? {
        val seen = dao.allCards().mapTo(mutableSetOf()) { it.exerciseId }
        val inSession = state.items.mapTo(mutableSetOf()) { it.exercise.id }
        val online = isOnline()
        val order = listOf(item.lessonId) +
            repo.index().lessons.map { it.id }.filter { it != item.lessonId }
        for (lessonId in order) {
            val next = repo.lesson(lessonId).exercises.firstOrNull {
                it.id !in seen && it.id !in inSession && (online || !it.needsModelCheck)
            }
            if (next != null) return SessionItem(lessonId, next)
        }
        return null
    }

    /**
     * 🧠 «уже знаю» прямо на перевёртыше (4.20) — то же, что кнопка в виджете
     * (`KnownActivity`): счёт верных до «выучено», интервал `srs.knownDays`,
     * две карточки — значение и обратный перевод. Подтверждение спрашивает
     * экран, сюда приходят уже с согласием.
     *
     * Из списка виджетов слово уходит сразу: иначе оно мелькало бы на
     * домашнем экране до следующей пересборки главного.
     */
    fun markKnown() {
        val state = _session.value ?: return
        val item = state.items[state.index]
        val lemma = VocabRepository.lemmaOf(item.exercise.id) ?: return
        val app = getApplication<Application>()
        WidgetWords.remove(app, lemma)
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            for (kind in listOf(VocabKind.Meaning, VocabKind.Recall)) {
                val id = VocabRepository.cardId(lemma, kind)
                dao.upsertCard(Scheduler.known(dao.card(id), id, VocabRepository.LESSON_ID, now))
            }
            WordWidget.redraw(app)
            FlipWidget.redraw(app)
        }
        _notice.value = "«${Ijekavica.show(lemma)}» — в выученных"
        next()
    }

    fun skipCurrent() {
        val state = _session.value ?: return
        // В строгом тесте пропуск — ошибка: иначе тест сдавался бы пропуском
        // всех заданий на произношение. В базу при этом не пишется ничего.
        if (state.strict) {
            lastAnswer = ""
            localResult(false, "Пропуск в тесте считается ошибкой.",
                state.current.referenceAnswer, "")
            return
        }
        val item = state.items[state.index]
        val seconds = noteTime(state, item.exercise, measure = false)
        lastAnswer = ""

        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val existing = dao.card(item.exercise.id)
            // Время потрачено, ответа не было: в счёт заданий пропуск не идёт,
            // иначе точность росла бы от того, что задания пропускают.
            noteAnswer(item, existing, seconds, correct = null)
            cardBeforeAnswer = item.exercise.id to existing
            dao.upsertCard(
                existing?.let { Scheduler.postpone(it, now) }
                    ?: Scheduler.skippedCard(item.exercise.id, item.lessonId, now)
            )
        }

        _session.value = state.copy(phase = Phase.Skipped(item.exercise.referenceAnswer))
    }

    /**
     * Вердикт по произнесённому: до [SPOKEN_ATTEMPTS] заходов на задание.
     *
     * Промах уходит в [Phase.Retry] и не трогает ни SRS, ни счёт урока —
     * засчитывается только последняя попытка. Так и в историях: отрезок
     * повторяют, пока не выйдет, потому что чаще всего исправлять надо не
     * произношение, а то, что движок услышал соседнее слово.
     *
     * Верный ответ засчитывается с любой попытки. Делить «с первого раза» и
     * «с третьего» здесь нечем: разницу между шатким произношением и осечкой
     * распознавания на устройстве не различить, а `Scheduler` из двух зол
     * должен выбирать мягкое.
     *
     * Время заданию это не приписывает лишнего: [Pace] считает от показа
     * задания до вердикта, а вердикт один — значит попытки войдут в замер как
     * часть одного и того же задания, чем они и являются.
     */
    private fun spokenResult(correct: Boolean, expected: String, answer: String) {
        val used = (_session.value?.phase as? Phase.Retry)?.attempts ?: 0
        if (correct || used + 1 >= SPOKEN_ATTEMPTS) {
            localResult(correct, "", expected, answer)
            return
        }
        _session.value = _session.value?.copy(
            phase = Phase.Retry(used + 1, answer, SPOKEN_ATTEMPTS - used - 1)
        )
    }

    /**
     * Дописывает к разбору замечание про сербскую и черногорскую формы.
     *
     * Впереди пояснения задания: «засчитано, но пишется иначе» — это про сам
     * ответ, а пояснение про грамматику подождёт строкой ниже.
     */
    private fun withReflexNote(answer: String, expected: String, note: String): String =
        listOfNotNull(LocalCheck.reflexNote(answer, expected), note.ifBlank { null })
            .joinToString(" ")

    private fun localResult(correct: Boolean, note: String, expected: String, answer: String) {
        record(correct)
        val state = _session.value ?: return
        val mistakes = state.mistakes + if (state.strict && !correct) 1 else 0
        _session.value = state.copy(
            phase = Phase.Result(
                correct,
                // В строгом тесте после ошибки видно, сколько их ещё можно.
                if (state.strict && !correct) {
                    listOf(
                        if (mistakes > STRICT_MISTAKES) "Это четвёртая ошибка — тест не сдан."
                        else "Ошибок: $mistakes из $STRICT_MISTAKES.",
                        note
                    ).filter { it.isNotBlank() }.joinToString(" ")
                } else note,
                "", expected, answer
            ),
            correct = state.correct + if (correct && !state.items[state.index].retry) 1 else 0,
            mistakes = mistakes
        )
    }

    /**
     * Проверка свободного перевода: сперва память о засчитанных ответах, потом сеть.
     *
     * Попадание — это не «примерно то же самое», а буквально тот же запрос,
     * который уже отправлялся (см. `HaikuChecker.key`). Поэтому вердикт из
     * памяти проходит ровно тот же путь, что живой: карточка SRS двигается,
     * счётчик растёт, откат по жалобе работает. Кэш подменяет поход в сеть,
     * а не разбор результата.
     *
     * [Phase.Checking] выставляется только после промаха: на попадании ждать
     * нечего, и «Проверяю…» мелькнуло бы зря.
     */
    private fun checkWithModel(
        task: String,
        reference: String,
        answer: String,
        toNative: Boolean = false
    ) {
        val exerciseId = _session.value?.current?.id.orEmpty()
        checking = true

        // Ответ, совпавший с эталоном, модели не показываем вовсе.
        //
        // Заведено по четырём жалобам подряд на одно задание (l07e05,
        // «Ne mogu danas, radim»): ученик писал то же самое без запятой, а
        // Haiku раз за разом отвечала «пропущена запятая» и ставила «неверно»
        // — хотя в системном промпте прямым текстом сказано, что пунктуация не
        // проверяется. Промпт — просьба, `matchesTyped` — правило.
        //
        // Сверка тут та же, что у заданий на форму: регистр, пунктуация и
        // пробелы не в счёт, диакритика в счёт, экавица засчитывается. То есть
        // засчитывается ровно то, что и так верно, — а спорное по-прежнему
        // уходит модели.
        //
        // Побочная выгода крупнее самой починки: точный ответ перестал стоить
        // и денег, и ожидания сети. Раньше он обходился в 0,1 ¢ и полторы
        // секунды даже тогда, когда совпадал с эталоном буква в букву.
        if (LocalCheck.matchesTyped(answer, reference)) {
            checking = false
            localResult(
                correct = true,
                note = withReflexNote(answer, reference, ""),
                expected = reference,
                answer = answer
            )
            return
        }

        viewModelScope.launch {
            try {
                val key = checker.key(task, reference, answer, toNative)
                val known = Trace.span("база: память вердиктов") { cache.find(key) }
                if (known != null) {
                    cache.countHit()
                    // В памяти лежат только засчитанные ответы, отсюда correct = true.
                    showVerdict(Verdict(true, known.feedback, known.better), reference, answer)
                    return@launch
                }

                _session.value = _session.value?.copy(phase = Phase.Checking)
                when (val result = Trace.span("сеть: проверка у Haiku") {
                    checker.check(task, reference, answer, toNative)
                }) {
                    is CheckResult.Ok -> {
                        val v = result.verdict
                        cache.countAsked()
                        if (v.correct) {
                            cache.remember(
                                hash = key,
                                exerciseId = exerciseId,
                                task = task,
                                reference = reference,
                                answer = answer,
                                feedback = v.feedback,
                                better = v.better
                            )
                        }
                        showVerdict(v, reference, answer)
                    }
                    is CheckResult.Failed -> {
                        _session.value = _session.value?.copy(
                            phase = Phase.Blocked("Проверка не прошла: ${result.message}")
                        )
                    }
                }
            } finally {
                checking = false
            }
        }
    }

    private fun showVerdict(v: Verdict, reference: String, answer: String) {
        record(v.correct)
        _session.value = _session.value?.copy(
            phase = Phase.Result(v.correct, v.feedback, v.better, reference, answer),
            correct = (_session.value?.correct ?: 0) + if (v.correct) 1 else 0
        )
    }

    fun retryAfterBlock() {
        _session.value = _session.value?.copy(phase = Phase.Input)
    }

    /**
     * Замер времени на задание.
     *
     * Два разных числа из одного отсчёта. [Pace.record] уточняет, сколько
     * занимает задание такого типа, — из этого считается, что влезает в
     * пятнадцать минут. [Pace.spend] списывает время с дневного бюджета, и
     * списывается оно в любом занятии, не только в ежедневном: урок, пройденный
     * руками из вкладки, — это тоже потраченное на язык время.
     *
     * [measure] снимается при пропуске: пропустить можно мгновенно, и такие
     * замеры сделали бы тип вдвое быстрее, чем он есть. Время при этом всё
     * равно списывается — оно потрачено.
     */
    /**
     * Сколько списано за нынешний урок. Счёт живёт здесь, а не в
     * [SessionState]: после [noteTime] вызывающие пишут в сессию копию своего
     * `state`, и прибавка в самой сессии затиралась бы. Урок опознаётся по
     * названию и первому заданию — сменился, счёт начинается заново.
     */
    private var spentKey: String? = null
    private var spentSum = 0

    private fun lessonKey(state: SessionState) =
        state.title + "|" + state.items.firstOrNull()?.exercise?.id

    private fun spentFor(state: SessionState): Int =
        if (spentKey == lessonKey(state)) spentSum else 0

    private fun noteTime(state: SessionState, ex: Exercise, measure: Boolean = true): Int {
        val spent = noteTimeRaw(state, ex, measure)
        val key = lessonKey(state)
        if (key != spentKey) { spentKey = key; spentSum = 0 }
        spentSum += spent
        return spent
    }

    private fun noteTimeRaw(state: SessionState, ex: Exercise, measure: Boolean): Int {
        if (state.shownAt <= 0L) return 0
        // Время, когда человека не было, не идёт ни в темп, ни в отчёт, ни в
        // дневную норму — см. [Touch]. Вычитается до всего остального, иначе
        // простой попал бы в замер типа задания и раздул бы его навсегда.
        val idle = Touch.idleSince(state.shownAt)
        val seconds =
            ((System.currentTimeMillis() - state.shownAt) / 1000.0 - idle).coerceAtLeast(0.0)
        if (measure) pace.record(ex.typeName, seconds)
        // Возвращаем то, что реально списано: в отчёт должно уйти ровно то же
        // время, каким ежедневное задание меряет свои пятнадцать минут.
        return pace.spend(seconds)
    }

    private fun record(correct: Boolean) {
        val state = _session.value ?: return
        // Срез не двигает ничего: ни интервалов, ни счёта дня, ни темпа.
        // Прибор, который меняет измеряемое, мерит собственный след — и
        // заодно испортил бы «секунды на ответ» в отчёте, потому что без
        // подсказок отвечают заметно дольше обычного.
        if (state.checkup) return
        // Строгий тест — тоже проверка, а не занятие: в повторения не пишет.
        if (state.strict) return
        val item = state.items[state.index]
        // Повтор ошибки: время занятия идёт, расписание и счёт дня — нет.
        if (item.retry) {
            noteTime(state, item.exercise)
            cardBeforeAnswer = null
            return
        }
        // Сырые секунды снимаются **до** noteTime: тот отдаёт уже списанное,
        // а списанное у ответа быстрее полутора секунд равно нулю — то есть
        // ровно самый уверенный ответ выглядел бы как «времени не было».
        val elapsed = if (state.shownAt > 0) {
            ((System.currentTimeMillis() - state.shownAt) / 1000.0 -
                Touch.idleSince(state.shownAt)).coerceAtLeast(0.0)
        } else {
            0.0
        }
        val seconds = noteTime(state, item.exercise)
        // Подсмотрел подсказку — лёгким ответ не бывает, а в повторении и
        // верным не считается (см. Exercise.Choice.hint).
        val peeked = peekedId == item.exercise.id
        val easy = correct && !peeked && confident(item.exercise.typeName, elapsed)
        // Показ парадигмы — знакомство, а не ответ: таблица показана целиком и
        // ошибиться в ней нечем. В счёт ответов дня он идёт как пропуск —
        // время стоит, ответом не считается; иначе доля верных росла бы от
        // экрана, на котором нельзя ошибиться. См. Scheduler.shown.
        val shown = (item.exercise as? Exercise.Table)?.ask == false
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val existing = dao.card(item.exercise.id)
            noteAnswer(item, existing, seconds, if (shown) null else correct)
            cardBeforeAnswer = item.exercise.id to existing
            // Перевёртыш формы не вправе завести `decl`: первая встреча с
            // парадигмой — таблица целиком, и одна ячейка отняла бы её. Время
            // и ответ в счёт дня идут, расписание не трогается.
            if (existing == null && (item.exercise as? Exercise.Card)?.form == true) {
                return@launch
            }
            val updated: CardEntity = when {
                shown -> when {
                    existing == null -> Scheduler.shownCard(item.exercise.id, item.lessonId, now)
                    // Тренировка расписания не двигает, но счётчик повторений
                    // показ обязан сдвинуть с нуля: иначе таблица в ней
                    // навсегда остаётся знакомством и возвращается первым же
                    // заданием. См. Scheduler.shownInPractice — там и цена.
                    state.practice -> Scheduler.shownInPractice(existing)
                    else -> Scheduler.shown(existing, now)
                }
                existing == null ->
                    Scheduler.newCard(item.exercise.id, item.lessonId, correct, now, easy)
                // Карточка уже есть — значит это повторение, а не первая
                // встреча: подсмотрел и выбрал верно — «не вспомнил». Слово
                // вернётся через несколько часов, но ошибкой это не считается
                // (решение Кати). Неверный ответ идёт обычным путём.
                peeked && correct && state.practice -> existing
                peeked && correct -> Scheduler.postpone(existing, now)
                // Тренировка вне расписания интервал не двигает: см. Scheduler.
                state.practice -> Scheduler.practice(existing, correct, now)
                // Перевёртыши берут слова не по расписанию, поэтому
                // несозревшая карточка идёт как тренировка, а созревшая —
                // обычным ответом. См. SessionState.offSchedule; то же
                // правило, что у `Scheduler.recalled` в виджете.
                state.offSchedule && existing.dueAt > now ->
                    Scheduler.practice(existing, correct, now)
                else -> Scheduler.update(existing, correct, now, easy)
            }
            dao.upsertCard(updated)
        }
    }

    /**
     * Уверенный ли это ответ — то есть заметно быстрее обычного.
     *
     * Сравнивается со средним **по этому же типу задания** (`Pace.seconds`), а
     * не с общим: выбрать вариант быстрее, чем набрать фразу, само по себе, и
     * общий порог объявил бы лёгкими все `choice` подряд.
     *
     * Ноль в `srs.easyUnder` выключает послабление целиком. Нулевое время —
     * это «замера не было» (задание показано не через сессию), и уверенностью
     * оно не считается: молчание не ответ.
     */
    private fun confident(type: String, elapsed: Double): Boolean {
        val ratio = Config.current.srs.easyUnder
        if (ratio <= 0.0 || elapsed <= 0.0) return false
        return elapsed <= pace.seconds(type) * ratio
    }

    /**
     * Жалоба на текущее задание.
     *
     * Пишется в JSONL и заодно откатывает карточку к состоянию до ответа:
     * если задание кривое, ответ на него ничего не говорит о знаниях, а лапс
     * вернул бы карточку через 10 минут и мешал бы до самой починки урока.
     */
    fun complain(reason: ComplaintReason, note: String) {
        val state = _session.value ?: return
        val item = state.items[state.index]
        val result = state.phase as? Phase.Result

        viewModelScope.launch {
            complaints.append(
                Complaint(
                    ts = complaints.now(),
                    exerciseId = item.exercise.id,
                    lessonId = item.lessonId,
                    type = item.exercise.typeName,
                    reason = reason.code,
                    note = note.trim(),
                    userAnswer = lastAnswer,
                    expected = item.exercise.referenceAnswer,
                    verdict = result?.let {
                        ComplaintVerdict(it.correct, it.feedback, it.better)
                    },
                    versionCode = BuildConfig.VERSION_CODE,
                    versionName = BuildConfig.VERSION_NAME
                )
            )

            // Жалоба ставит под сомнение и то, что по этому заданию засчитано
            // раньше: при неверном эталоне модель сравнивала ответ не с тем.
            cache.forget(item.exercise.id)

            val snapshot = cardBeforeAnswer
            if (snapshot != null && snapshot.first == item.exercise.id) {
                val before = snapshot.second
                if (before == null) dao.deleteCard(item.exercise.id) else dao.upsertCard(before)
            }

            _session.value = _session.value?.copy(complaintFiled = true)
            sendComplaints()
        }
    }

    fun next() {
        val state = _session.value?.let(::requeueWrong) ?: return
        // Строгий тест обрывается на четвёртой ошибке: попытка кончилась, раздел
        // не открывается, в базу не пишется ничего.
        if (state.strict && state.mistakes > STRICT_MISTAKES) {
            _session.value = state.copy(spentSeconds = spentFor(state), finished = true, failed = true)
            return
        }
        if (state.endless && state.index + 1 >= state.items.size) {
            more(state)
        } else if (state.index + 1 >= state.items.size) {
            finish(state)
        } else {
            _session.value = state.copy(
                index = state.index + 1,
                phase = Phase.Input,
                shownAt = System.currentTimeMillis(),
                complaintFiled = false
            )
        }
    }

    /**
     * Неверно отвеченное уходит в конец урока и возвращается, пока не будет
     * отвечено верно (Катя, 14.10.2026; заметка 278). Пропуск ошибкой не
     * считается. Задание, на которое пожаловались, не возвращается: если оно
     * сломано, урок иначе не закончить никогда.
     */
    private fun requeueWrong(state: SessionState): SessionState {
        val result = state.phase as? Phase.Result ?: return state
        if (!state.retryWrong || result.correct || state.complaintFiled) return state
        return state.copy(items = state.items + state.items[state.index].copy(retry = true))
    }

    /** Добор порции идёт сейчас: второе нажатие «Дальше» не должно звать его снова. */
    private var growing = false

    /**
     * Следующая порция бесконечного захода. Последняя порция в неё не берётся
     * (см. [flipBatch]); не нашлось вовсе ничего — заход кончается как
     * обычный.
     */
    private fun more(state: SessionState) {
        if (growing) return
        growing = true
        viewModelScope.launch {
            val recent = state.items.takeLast(VOCAB_LIMIT).mapTo(mutableSetOf()) { it.exercise.id }
            val batch = flipBatch(state.flipForms, recent)
            growing = false
            val now = _session.value ?: return@launch
            if (batch.isEmpty()) {
                finish(now)
                return@launch
            }
            _session.value = now.copy(
                items = now.items + batch,
                index = now.index + 1,
                phase = Phase.Input,
                shownAt = System.currentTimeMillis(),
                complaintFiled = false
            )
        }
    }

    private fun finish(state: SessionState) {
        viewModelScope.launch {
            if (state.strict) {
                // Сдан строгий тест: засчитываются все уроки до него
                // включительно, их слова открываются в словаре, следующий
                // раздел отпирается. Время дня и повторения не трогаются.
                val testId = state.items.first().lessonId
                val refs = repo.index().lessons
                val done = dao.lessonProgress().mapTo(mutableSetOf()) { it.lessonId }
                val now = System.currentTimeMillis()
                for (ref in refs.take(refs.indexOfFirst { it.id == testId } + 1)) {
                    if (ref.id in done) continue
                    val total = repo.lesson(ref.id).exercises.size
                    dao.upsertLesson(
                        LessonProgressEntity(
                            lessonId = ref.id,
                            completedAt = now,
                            correct = if (ref.id == testId) state.correct else total,
                            total = total
                        )
                    )
                }
                _session.value = state.copy(spentSeconds = spentFor(state), finished = true)
                autoSaveProgress()
                return@launch
            }
            var closed = 0
            if (!state.isReview) {
                val lessonId = state.items.first().lessonId
                // Урок, пройденный второй раз, вторым в счёт не идёт: запись о
                // нём переписывается, а закрыт он был однажды.
                if (dao.lessonProgress().none { it.lessonId == lessonId }) closed++
                dao.upsertLesson(
                    LessonProgressEntity(
                        lessonId = lessonId,
                        completedAt = System.currentTimeMillis(),
                        correct = state.correct,
                        total = state.firstTotal
                    )
                )
            }
            if (state.checkup) {
                val now = System.currentTimeMillis()
                dao.addCheckup(
                    CheckupEntity(
                        takenAt = checkupStartedAt.takeIf { it > 0 } ?: now,
                        day = LocalDate.now().toString(),
                        total = state.items.size,
                        correct = state.correct,
                        seconds = ((now - (checkupStartedAt.takeIf { it > 0 } ?: now)) / 1000).toInt()
                    )
                )
                _session.value = state.copy(spentSeconds = spentFor(state), finished = true)
                return@launch
            }
            if (state.daily) closed += closePortionedLessons(state)
            bump(sessions = 1, lessons = closed)
            _session.value = state.copy(spentSeconds = spentFor(state), finished = true)
            maybeCelebrate(state)
            autoSaveProgress()
        }
    }

    /**
     * Отметить уроки, которые ежедневное задание довело до конца.
     *
     * Урок оно вводит порциями по несколько заданий, поэтому «пройден» тут не
     * событие конца сессии, а факт: у всех заданий урока появились карточки.
     * Без этой записи урок остался бы вечно незакрытым — и на главном экране,
     * и для [nextPortion], который начал бы вводить его заново.
     *
     * В счёт идут задания, отвеченные верно хоть раз за всю жизнь карточки.
     * Для урока, растянутого на три дня, «сколько угадал с первого раза»
     * смысла уже не имеет — а вот сколько из него держится, имеет.
     */
    private suspend fun closePortionedLessons(state: SessionState): Int {
        var closed = 0
        val touched = state.items.map { it.lessonId }
            .distinct()
            .filter { it != VocabRepository.LESSON_ID }
        val finished = dao.lessonProgress().mapTo(mutableSetOf()) { it.lessonId }
        for (lessonId in touched) {
            if (lessonId in finished) continue
            val total = repo.lesson(lessonId).exercises.size
            val cards = dao.cardsIn(lessonId)
            if (cards.size < total) continue
            dao.upsertLesson(
                LessonProgressEntity(
                    lessonId = lessonId,
                    completedAt = System.currentTimeMillis(),
                    correct = cards.count { it.correct > 0 },
                    total = total
                )
            )
            closed++
        }
        return closed
    }

    fun expectedAnswer(): String = _session.value?.current?.referenceAnswer.orEmpty()

    private fun isOnline(): Boolean {
        val cm = getApplication<Application>()
            .getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
