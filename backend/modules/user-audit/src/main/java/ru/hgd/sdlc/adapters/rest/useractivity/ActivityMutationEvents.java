package ru.hgd.sdlc.adapters.rest.useractivity;

import lombok.RequiredArgsConstructor;

import jakarta.servlet.http.HttpServletRequest;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Строка события изменения: тип, имя действия, объект и детали. Объект и детали журнал берёт
 * у самого запроса — путь, тело и ответ; состояние сущности он не читает, поэтому успешный
 * запрос изменения остаётся событием всегда: изменилось что-нибудь или нет, журналу не известно.
 */
@RequiredArgsConstructor
final class ActivityMutationEvents {

    private final ActivityDetailsSanitizer sanitizer;
    private static final String REPAIR_STATUS_FAILED = "failed";
    private static final String REPAIR_STATUS_RUNNING = "running";
    private static final String REPAIR_FAILED_CODE = "catalog_repair_failed";
    private static final String REPAIR_RUNNING_CODE = "catalog_repair_running";
    private static final String EFFECT = "effect";
    private static final String PROJECT_TYPE = "project";
    private static final String PROJECT_DELETION_SHAPE = "projects/{}";

    /** Дополняет строку события изменения и возвращает её; {@code action} — имя действия, которое вывел маршрут. */
    UserActivityRecord.UserActivityRecordBuilder event(HttpServletRequest request, String action, String method,
                                                       String pattern, int status, boolean accountManagement,
                                                       boolean teamManagement, boolean succeeded,
                                                       UserActivityRecord.UserActivityRecordBuilder record) {
        Map<String, String> variables = UserActivityRoutes.uriVariables(request);
        UUID pathProject = ActivityRequestFacts.uuid(UserActivityRoutes.projectId(variables));
        boolean publication = UserActivityRoutes.isPublication(pattern);
        boolean catalogueRepair = UserActivityRoutes.isCatalogueRepair(method, pattern);
        // ремонт каталога меняет записи каталога, а не настройку: его объект — сам каталог
        String entityType = catalogueRepair ? UserActivityHttpInterceptor.CATALOGUE_ID : UserActivityRoutes.entityType(pattern);
        String pathEntityId = publication
                ? UserActivityRoutes.publicationEntityId(pattern, variables)
                : UserActivityRoutes.entityId(pattern, variables);
        // у создания идентификатор появляется только в ответе — берём из него
        String createdId = ActivityResponseFacts.createdId(request);
        boolean creates = UserActivityRoutes.creates(method, pattern);
        String entityId = creates ? firstNonNull(createdId, pathEntityId) : firstNonNull(pathEntityId, createdId);
        if (creates && createdId == null && status >= 400) {
            // сущности не появилось: идентификатор в пути принадлежит тому, из чего её создавали
            entityType = firstNonNull(UserActivityRoutes.createdFrom(pattern), entityType);
        }
        boolean draftDeletion = UserActivityRoutes.isCatalogueDraftDeletion(method, pattern);
        // неудачная операция с учётной записью — то же событие, что успешная: отбор по типу не прячет отказы
        record.type(accountManagement ? UserActivityType.ADMIN_USER_CHANGED
                : teamManagement ? UserActivityType.ADMIN_SETTINGS_CHANGED : UserActivityType.USER_MUTATION)
                // направление операции (создание или изменение, включение или отключение) называет тело
                .action(UserActivityRoutes.namedAction(method, pattern, action,
                        ActivityRequestDetails.snapshot(request)))
                .entityType(entityType)
                .entityId(catalogueRepair ? UserActivityHttpInterceptor.CATALOGUE_ID : entityId);
        Map<String, Object> details = new LinkedHashMap<>();
        boolean legacyDecision = UserActivityRoutes.LEGACY_CATALOGUE_DECISIONS.contains(UserActivityRoutes.shape(pattern));
        if (publication || draftDeletion || legacyDecision) {
            details.put("version", String.valueOf(variables.get("version")));
            details.put("kind", entityType);
        }
        if (publication || legacyDecision) {
            // решение уходит без тела — advice не вызывается, имя решения даёт маршрут
            details.put("decision", publication ? UserActivityRoutes.lastSegment(pattern)
                    : UserActivityRoutes.lastSegment(pattern).toUpperCase(Locale.ROOT));
        }
        String version = ActivityResponseFacts.version(request);
        if (version != null) {
            details.put("version", version);
        }
        String launchProfileId = UserActivityRoutes.launchProfileId(pattern, variables);
        if (launchProfileId != null) {
            // запуск из профиля: профиль — в деталях и тогда, когда объект события — созданный запуск
            details.put("launch_profile_id", launchProfileId);
        }
        if (succeeded && PROJECT_TYPE.equals(entityType) && PROJECT_DELETION_SHAPE.equals(UserActivityRoutes.shape(pattern))) {
            // «удаление» проекта архивирует его: имя действия — контракт, эффект назван в деталях
            details.put(EFFECT, "archive");
        }
        if (catalogueRepair) {
            repairOutcome(request, record, details);
        }
        if (UserActivityRoutes.isRunCreation(method, pattern) && !succeeded) {
            details.put("launch_source", attemptedLaunchSource(pattern,
                    Boolean.TRUE.equals(ActivityRequestDetails.bodyFacts(request, sanitizer).get("debug_mode"))));
        }
        // сначала идентификаторы и режимы из тела, затем детали маршрута, последними — факты кода запроса
        Map<String, Object> eventDetails = ActivityRequestDetails.withBodyFacts(request, details, sanitizer);
        if (record.build().getProjectId() == null) {
            // путь проект не называет (расписание, команда запуска): его называет тело запроса
            record.projectId(ActivityRequestFacts.uuid(String.valueOf(eventDetails.get("project_id"))));
        }
        record.details(eventDetails);
        if (UserActivityRoutes.isRunCreation(method, pattern) && !succeeded) {
            attemptedRun(eventDetails, record);
        }
        return record;
    }

    /** Ремонт каталога отвечает 200 и тогда, когда ничего не починил: исход и числа называет тело ответа. */
    private static void repairOutcome(HttpServletRequest request, UserActivityRecord.UserActivityRecordBuilder record,
                                      Map<String, Object> details) {
        ActivityResponseFacts.CatalogueRepair repair = ActivityResponseFacts.catalogueRepair(request);
        if (repair == null) {
            return;
        }
        details.putAll(repair.facts());
        if (REPAIR_STATUS_FAILED.equals(repair.status())) {
            record.result(ActivityResult.FAILURE).errorCode(REPAIR_FAILED_CODE);
        } else if (REPAIR_STATUS_RUNNING.equals(repair.status())) {
            // зеркало каталога занято другим ремонтом: запрос ничего не сделал
            record.result(ActivityResult.FAILURE).errorCode(REPAIR_RUNNING_CODE);
        }
    }

    /** Источник, о котором говорит маршрут: у консоли запуска отладчик сценария отличается режимом отладки в теле. */
    private static String attemptedLaunchSource(String pattern, boolean debugMode) {
        return switch (UserActivityRoutes.shape(pattern)) {
            case "runs" -> (debugMode ? RunLaunchSource.FLOW_DEBUGGER : RunLaunchSource.RUN_CONSOLE).apiValue();
            case "projects/{}/runs", "projects/{}/launch-profiles/{}/runs" -> RunLaunchSource.PRODUCT_UI.apiValue();
            default -> RunLaunchSource.EXTERNAL_API.apiValue();
        };
    }

    /**
     * Неудачное создание запуска: запуска нет, и справочник не назовёт ни проект, ни сценарий.
     * Их называет попытка — идентификаторы, которые назвало тело запроса.
     */
    private static void attemptedRun(Map<String, Object> details, UserActivityRecord.UserActivityRecordBuilder record) {
        UserActivityRecord current = record.build();
        if (current.getProjectId() == null && details.get("project_id") != null) {
            record.projectId(ActivityRequestFacts.uuid(String.valueOf(details.get("project_id"))));
        }
        if (current.getEntityTitle() == null) {
            String flow = details.get("flow") instanceof String named ? named
                    : details.get("flow_canonical_name") instanceof String requested ? requested : null;
            if (flow != null) {
                record.entityTitle(flow);
            }
        }
    }

    private static String firstNonNull(String preferred, String fallback) {
        return preferred != null ? preferred : fallback;
    }
}
