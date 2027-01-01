import re

import httpx
from mcp.server.fastmcp.exceptions import ToolError


class HgError(ToolError):
    """Only these local messages and codes can cross the MCP boundary."""

    def __init__(self, code: str, message: str, *, retryable: bool = False):
        super().__init__(code)
        self.details = {"code": code, "message": message, "retryable": retryable}


def unknown(path: str) -> HgError:
    if path.endswith("/cancel"):
        return HgError("OUTCOME_UNKNOWN", "Исход остановки неизвестен. Проверьте этот запуск через get_run.")
    check = "list_runs и get_run" if path == "/runs/launch" else "get_gate и get_run"
    return HgError(
        "OUTCOME_UNKNOWN",
        f"Исход команды неизвестен. Проверьте {check}. Новая отправка может создать дубликат.",
    )


def http_error(response: httpx.Response, *, preflight: bool = False) -> HgError:
    status = response.status_code
    if preflight and status == 403:
        return HgError("USER_KEY_REQUIRED", "Для MCP требуется ключ USER с доступом к проекту.")
    code = f"HG_HTTP_{status}"
    message = {
        400: "Проверьте параметры запроса.",
        401: "Проверьте срок действия ключа и отзыв.",
        403: "У исполнителя отсутствует разрешение на действие.",
        404: "Объект не найден или недоступен.",
        409: "Обновите состояние объекта перед следующим действием.",
        422: "Проверьте параметры запроса.",
    }.get(status, "HG отклонил запрос или временно недоступен.")
    if status in {400, 409, 422}:
        try:
            error = response.json()["error"]
            if status == 409:
                conflict = error["code"]
                if isinstance(conflict, str) and re.fullmatch(r"[a-zA-Z0-9_]{1,64}", conflict):
                    code = conflict
                # OperationGateway currently reports both cases under the same conflict code.
                if error.get("message") == "Idempotency key is already in progress":
                    message = "Запрос ещё выполняется. Проверьте состояние операции."
                elif error.get("message") == "Idempotency key reused with different request":
                    message = "Данные команды отличаются от исходной команды."
                elif code.upper() == "ARTIFACT_VERSION_MISMATCH":
                    message = "Содержимое файла изменилось. Повторно выберите файл через get_gate."
                elif "VERSION" in code.upper():
                    message = "Обновите карточку гейта через get_gate."
            else:
                details = error.get("details") or {}
                field = details.get("field") or next(iter(details), None)
                if field == "errors":
                    field = None
                if isinstance(field, str) and re.fullmatch(r"[a-z][a-z0-9_]{0,63}", field):
                    message = f"Проверьте поле {field}."
        except (ValueError, KeyError, TypeError, AttributeError):
            pass
    key = response.request.headers.get("Authorization", "").removeprefix("ApiKey ")
    if key and (key in message or key in code):
        return HgError(f"HG_HTTP_{status}", "Проверьте запрос.")
    return HgError(code, message)
