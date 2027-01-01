import json
from uuid import UUID

from hg_mcp.errors import HgError, unknown


def command_payload(invocation_id: UUID, payload: dict) -> tuple[dict[str, str], bytes]:
    headers = {"Idempotency-Key": str(invocation_id), "Content-Type": "application/json"}
    body = json.dumps(
        payload, sort_keys=True, ensure_ascii=False, allow_nan=False, separators=(",", ":")
    ).encode("utf-8")
    if len(body) > 32 * 1024 * 1024:
        raise HgError("SIZE_LIMIT", "Сократите JSON команды до 32 МиБ с учётом Base64.")
    return headers, body


def command_result(path: str, status: int, data: dict) -> dict:
    if path.startswith("/runs/") and path.endswith("/cancel"):
        state = data.get("status")
        if data.get("run_id") != path.split("/")[2]:
            raise unknown(path)
        if status == 202 and state == "STOPPING":
            return {
                "run_id": data["run_id"], "status": state,
                "message": "Остановка выполняется. Проверьте итоговый статус через get_run.",
            }
        if status == 200 and state in ("CANCELLED", "COMPLETED", "FAILED"):
            return {"run_id": data["run_id"], "status": state}
        raise unknown(path)
    if status == 202:
        if not data.get("gate_id") or not data.get("run_id") or data.get("accepted", True) is not True:
            raise unknown(path)
        return {
            "accepted": True, "gate_id": data["gate_id"], "run_id": data["run_id"],
            "message": "Команда принята. Проверьте состояние через get_gate и get_run.",
        }
    if path == "/runs/launch" and not data.get("run_id"):
        raise unknown(path)
    return data
