import json
from uuid import UUID

from hg_mcp.errors import unknown


def command_payload(invocation_id: UUID, payload: dict) -> tuple[dict[str, str], bytes]:
    headers = {"Idempotency-Key": str(invocation_id), "Content-Type": "application/json"}
    body = json.dumps(
        payload, sort_keys=True, ensure_ascii=False, allow_nan=False, separators=(",", ":")
    ).encode("utf-8")
    return headers, body


def command_result(path: str, status: int, data: dict) -> dict:
    if status == 202:
        if not data.get("gate_id") or not data.get("run_id"):
            raise unknown(path)
        return {
            "accepted": True, "gate_id": data["gate_id"], "run_id": data["run_id"],
            "message": "Команда принята. Проверьте состояние через get_gate и get_run.",
        }
    if path == "/runs/launch" and not data.get("run_id"):
        raise unknown(path)
    return data
