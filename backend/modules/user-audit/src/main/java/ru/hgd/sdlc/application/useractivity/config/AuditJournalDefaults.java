package ru.hgd.sdlc.application.useractivity.config;

import java.time.Duration;

/**
 * Значения по умолчанию журнала действий пользователя, которые не вынесены в настройки
 * ({@link AuditUserActivityProperties}, {@link AuditStoreProperties}): таймауты и повторы писателя,
 * пределы маскирования, бюджеты слияния событий, лимиты сведений о запросе, размеры выборок.
 *
 * <p>Здесь только объявление значений: состав настроек и их значения по умолчанию это не меняет.
 * Константы протокола и формата (длины отпечатков, имена заголовков и ключей сведений, коды),
 * публичные константы контрактов и идентификаторы типов остаются в своих классах.
 */
public final class AuditJournalDefaults {

    private AuditJournalDefaults() {
    }

    /** Очередь писателя журнала: повторы, остановка и итоги серии отказов. */
    public static final class Writer {

        private Writer() {
        }

        /** Пауза перед первым повтором батча, который хранилище не приняло. */
        public static final long MIN_BACKOFF_MILLIS = 1_000;
        /** Предел роста паузы между повторами: при затяжном сбое писатель не обращается к хранилищу чаще. */
        public static final long MAX_BACKOFF_MILLIS = 60_000;
        /** С какой периодичностью нить просыпается, пока батч ждёт повтора: пришло новое — хранилище проверяют раньше паузы. */
        public static final long RETRY_TICK_MILLIS = 1_000;
        /** Строка о продолжающемся отказе — не чаще, чем раз в этот интервал: новый поток событий не превращает журнал приложения в спам. */
        public static final long STILL_FAILING_LOG_MILLIS = 10_000;
        /** Сколько при остановке ждут нить писателя. */
        public static final long SHUTDOWN_THREAD_WAIT_MILLIS = 5_000;
        /** Сколько при остановке пишется остаток очереди и повторы: дольше остановка не задерживается. */
        public static final long SHUTDOWN_FLUSH_MILLIS = 10_000;
        /** Пауза между повторами сброса очереди при остановке. */
        public static final long SHUTDOWN_RETRY_PAUSE_MILLIS = 500;
        /** Скольких отвержений одного батча по содержимому хватает, чтобы делить его на части. */
        public static final int ISOLATION_AFTER_REJECTIONS = 2;
        /** Скольких событий отчёт писателя называет поимённо (отбракованные и потерянные); остальные входят в итог числом. */
        public static final int REPORT_ITEM_LIMIT = 50;
        /** Не чаще, чем раз в этот интервал, метка состояния узнаёт число ждущих событий: запись маленькая, но она на каждом отказе. */
        public static final long PENDING_REFRESH_MILLIS = 1_000;
        /** Сколько ждущих итогов метка состояния хранит: при затяжном сбое их добавляет каждая остановка с потерями. */
        public static final int MAX_PENDING_REPORTS = 20;

    }

    /** Серии отказов компонентов и напоминания о них. */
    public static final class Availability {

        private Availability() {
        }

        /** Как часто открытая серия напоминает о себе событием «компонент недоступен». */
        public static final Duration STILL_UNAVAILABLE_AFTER = Duration.ofMinutes(60);
    }

    /** Кеш настроек журнала. */
    public static final class Settings {

        private Settings() {
        }

        /** Срок жизни прочитанных настроек: изменение применяется не позднее, чем через этот интервал. */
        public static final long CACHE_TTL_MILLIS = 30_000;
        /** Сколько раз чтение начинается заново, если настройки меняются всё это время: дальше действует последнее прочитанное. */
        public static final int REFILL_ATTEMPTS = 5;
    }

    /** Кеш недавних идентификаторов событий в записывающем сервисе. */
    public static final class Recorder {

        private Recorder() {
        }

        /** Сколько идентификаторов событий помнится одновременно, чтобы повторное предложение не писалось дважды. */
        public static final int MAX_REMEMBERED_EVENT_IDS = 10_000;
        /** Срок жизни записи о недавнем событии. */
        public static final Duration EVENT_ID_LIFETIME = Duration.ofMinutes(10);
    }

    /** Пределы маскирования: чему журнал доверяет в сведениях события. */
    public static final class Sanitizer {

        private Sanitizer() {
        }

        /** Предел длины строки в сведениях события. */
        public static final int MAX_STRING_LENGTH = 500;
        /** Длина строки в событии, которое не уложилось в предел: идентификаторы и параметры остаются целыми. */
        public static final int COMPACT_STRING_LENGTH = 120;
        /** Длина строки, когда и компактное событие уступило всеми рядовыми ключами: остаётся начало значения. */
        public static final int MINIMAL_STRING_LENGTH = 32;
        /** Предел числа ключей в одном разделе сведений. */
        public static final int MAX_KEYS = 40;
        /** Столько идентификаторов показанных записей событие просмотра называет (хвост списка). */
        public static final int MAX_SHOWN_IDS = 100;
        /** Предел глубины вложенности сведений. */
        public static final int MAX_DEPTH = 7;
        /** Предел сведений одного события целиком; событие, которое в него не укладывается, уступает постепенно. */
        public static final int MAX_JSON_LENGTH = 16_000;
        /** Сколько фрагментов текста разбирается как JSON; дальше остаются только шаблоны значений. */
        public static final int MAX_JSON_ATTEMPTS = 50;
    }

    /** Пределы сведений и фактов о запросе в событии. */
    public static final class Details {

        private Details() {
        }

        /** Предел числа элементов одного перечня в сведениях события: список изменений, список значений, разница настроек. */
        public static final int MAX_ITEMS = 50;
        /** Предел числа фактов запроса в одном событии. */
        public static final int MAX_FACTS = 32;
        /** Сколько полей-кандидатов собирается до отбора: известные идентификаторы выбираются из них первыми. */
        public static final int MAX_CANDIDATES = 256;
        /** Предел длины значения факта запроса. */
        public static final int MAX_VALUE_LENGTH = 128;
        /** Скольких объектов событие называет: как у идентификаторов тела. */
        public static final int MAX_CHAT_ENTITIES = 20;
        /** Предел длины ключа контекста ассистента в сведениях события. */
        public static final int MAX_CONTEXT_KEY_LENGTH = 120;
    }

    /** Лимиты сведений о HTTP-запросе: параметры выборки. */
    public static final class Http {

        private Http() {
        }

        /** Сколько параметров выборки называет событие просмотра. */
        public static final int MAX_QUERY_PARAMS = 20;
    }

    /** Бюджеты слияния событий: входы и отклонённые учётные данные. Само окно слияния задаётся настройкой. */
    public static final class Coalescing {

        private Coalescing() {
        }

        /** Предел числа ключей слияния, которые держутся открытыми: без предела разные ключи накапливаются без границы. */
        public static final int MAX_TRACKED_KEYS = 10_000;
        /**
         * Разных ключей слияния отклонённых учётных данных за окно не больше этого числа: их вводит клиент,
         * и без предела каждый новый неверный ключ или токен становился бы строкой журнала — накопление
         * анонимных строк не имело бы границы. Излишек сливается в одно окно переполнения по адресу и причине.
         */
        public static final int MAX_REJECTION_KEYS = 500;
        /** Адрес в ключе переполнения свёрнут в столько корзин: перебор адресов не плодит окна. */
        public static final int OVERFLOW_ADDRESS_BUCKETS = 16;
        /**
         * Предел числа самих окон переполнения. Их ключ — вид, причина и корзина адреса, без имени действия:
         * имя метода запроса выбирает клиент, и с ним в ключе каждый новый токен метода открывал своё окно.
         */
        public static final int MAX_OVERFLOW_WINDOWS = 256;
        /**
         * Доля бюджета для отказов, которые называют известную учётную запись или ключ (пароль не подошёл,
         * учётная запись отключена): их выделяет отдельный счётчик, чтобы поток анонимного мусора не лишил
         * журнал этих отказов.
         */
        public static final int MAX_IDENTIFIED_REJECTION_KEYS = 300;
        /** Сколько разных анонимных ключей открывается на корзину адресов: один клиент не занимает весь анонимный бюджет. */
        public static final int MAX_ANONYMOUS_KEYS_PER_BUCKET = 16;
        /** Как часто проверяются закрывшиеся окна: десятая доля окна, но не реже раза в секунду. */
        public static final int SWEEP_SHARE = 10;
    }

    /** Ссылки событий на объекты: извлечение из сведений, обратное заполнение и сверка. */
    public static final class Refs {

        private Refs() {
        }

        /** Предел ссылок на событие: индекс служит поиску по одному идентификатору, а выгрузке деталей — нет. */
        public static final int MAX_REFS = 64;
        /** Глубина обхода сведений: ключ события — первая, состояние объекта — вторая, разница поля — третья. */
        public static final int MAX_DEPTH = 4;
        /** Предел длины идентификатора объекта: длиннее — не идентификатор. */
        public static final int MAX_ID_LENGTH = 128;
        /** Строк в партии обратного заполнения: чтение, вывод и вставка — партией, следующая начинается с номера за последней. */
        public static final int BACKFILL_BATCH = 1000;
        /**
         * Ссылок в одном операторе вставки. У ссылки три параметра, а протокол принимает не больше 32 767
         * на оператор; партия читается по {@value #BACKFILL_BATCH} строк и укладывается в один-два оператора, а не
         * в оператор на каждую ссылку: обмен с базой на каждую ссылку и делал проход по журналу долгим.
         */
        public static final int REFS_PER_STATEMENT = 8_000;
    }

    /** Очистка журнала по сроку удержания и квоте. */
    public static final class Archive {

        private Archive() {
        }

        /** Строк удаляется за один шаг очистки: большой журнал очищается шагами, не одной длинной транзакцией. */
        public static final int CLEANUP_CHUNK_SIZE = 5000;
    }

    /** Приём и отправка событий через Kafka. */
    public static final class Kafka {

        private Kafka() {
        }

        /** Сколько раз один и тот же батч может не записаться целиком, прежде чем записи пишутся по одной. */
        public static final int WHOLE_BATCH_ATTEMPTS = 3;
        /** Сколько раз одна запись пишется отдельно, прежде чем база считается отвергнувшей её. */
        public static final int SINGLE_RECORD_ATTEMPTS = 3;
        /** Таймаут отправки батча, если для отправителя не задан свой. */
        public static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(30);
        /** Предел длины сообщения об ошибке в строке журнала приложения о неотправленной записи. */
        public static final int LOG_ERROR_MESSAGE_LENGTH = 500;
    }

    /** Журнал входа по токену внешнего провайдера. */
    public static final class Oidc {

        private Oidc() {
        }

        /** Сколько разных токенов входа помнится одновременно для слияния повторов. */
        public static final int MAX_TRACKED_TOKENS = 4096;
        /** Токен длиннее в журнал не разбирается: полезная нагрузка нужна только как факт наличия имени. */
        public static final int MAX_TOKEN_LENGTH = 16_000;
    }

    /** Чтение журнала: список, сводка и выгрузка. */
    public static final class Query {

        private Query() {
        }

        /** Предел размера страницы, который принимает запрос списка. */
        public static final int MAX_LIMIT = 200;
        /** Окно, за которое считается сводка журнала. */
        public static final Duration SUMMARY_WINDOW = Duration.ofHours(24);
        /** Строк выгрузка читает из хранилища за один шаг: в памяти одна страница, следующие идут по курсору. */
        public static final int EXPORT_PAGE_SIZE = 500;
        /**
         * Предел размера файла выгрузки в байтах — вместе с BOM и строкой заголовка. Строка события пишется
         * целиком и только пока файл с ней укладывается в предел; строка сверх предела и все после неё
         * в файл не входят.
         */
        public static final long EXPORT_MAX_BYTES = 16L * 1024 * 1024;
    }

    /** Хранилище журнала, когда настроенный предел недоступен. */
    public static final class Store {

        private Store() {
        }

        /** Предел ожидания читателя: у тестовой базы на одном пуле нет настроенного предела. */
        public static final long READ_TIMEOUT_MILLIS = 30_000;
        /** Пауза между попытками открыть хранилище, пока база журнала недоступна. */
        public static final long OPEN_RETRY_MILLIS = 10_000;
    }
}
