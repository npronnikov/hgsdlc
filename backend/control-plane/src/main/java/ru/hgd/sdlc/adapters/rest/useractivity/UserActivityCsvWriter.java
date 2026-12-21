package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.application.useractivity.service.UserActivityEventMapper;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Выгрузка журнала в CSV: разделитель «;» (Excel с русской локалью), кавычки по RFC 4180,
 * UTF-8 с BOM, чтобы Excel сразу определял кодировку. Ячейка, начинающаяся с символа формулы,
 * предваряется апострофом: таблица не выполняет её как формулу.
 */
final class UserActivityCsvWriter {

    private static final String[] HEADER = {
            "occurred_at", "seq", "user_id", "username_snapshot", "event_type", "category", "action",
            "entity_type", "entity_id", "entity_title", "project_id", "result", "error_code",
            "ip", "user_agent", "http_method", "http_path", "status_code", "on_behalf_of",
            "is_scheduled", "coalesce_count", "details_json",
            "request_id", "session_id", "auth_method", "source_node", "error_message", "schema_version"
    };

    private UserActivityCsvWriter() {
    }

    static byte[] write(List<UserActivityEventEntity> events) {
        StringBuilder out = new StringBuilder("\uFEFF");
        out.append(String.join(";", HEADER)).append("\r\n");
        for (UserActivityEventEntity event : events) {
            for (int i = 0; i < HEADER.length; i++) {
                if (i > 0) {
                    out.append(';');
                }
                out.append(cell(value(event, HEADER[i])));
            }
            out.append("\r\n");
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String value(UserActivityEventEntity event, String column) {
        return switch (column) {
            case "occurred_at" -> String.valueOf(event.getOccurredAt());
            case "seq" -> String.valueOf(event.getSeq());
            case "user_id" -> event.getUserId();
            case "username_snapshot" -> event.getUsernameSnapshot();
            case "event_type" -> String.valueOf(event.getEventType());
            case "category" -> event.getEventType().category().key();
            case "action" -> event.getAction();
            case "entity_type" -> event.getEntityType();
            case "entity_id" -> event.getEntityId();
            case "entity_title" -> event.getEntityTitleSnapshot();
            case "project_id" -> String.valueOf(event.getProjectId());
            case "result" -> String.valueOf(event.getResult());
            case "error_code" -> event.getErrorCode();
            case "ip" -> event.getIp();
            case "user_agent" -> event.getUserAgent();
            case "http_method" -> event.getHttpMethod();
            case "http_path" -> event.getHttpPath();
            case "status_code" -> event.getStatusCode() == null ? null : String.valueOf(event.getStatusCode());
            case "on_behalf_of" -> event.getOnBehalfOf();
            case "is_scheduled" -> String.valueOf(event.isScheduled());
            case "coalesce_count" -> String.valueOf(event.getCoalesceCount());
            case "details_json" -> event.getDetailsJson();
            case "request_id" -> event.getRequestId();
            case "session_id" -> event.getSessionId();
            case "auth_method" -> event.getAuthMethod();
            case "source_node" -> event.getSourceNode();
            case "error_message" -> event.getErrorMessage();
            // версия схемы — своя у каждой строки: в таблицу попадают и записи других версий контракта
            case "schema_version" -> String.valueOf(UserActivityEventMapper.schemaVersion(event));
            default -> null;
        };
    }

    private static String cell(String value) {
        if (value == null) {
            return "";
        }
        if (!value.isEmpty() && "=+-@\t\r\n".indexOf(value.charAt(0)) >= 0) {
            value = "'" + value;
        }
        if (value.indexOf(';') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }
}
