"""Small HTTP adapter for HG SDLC outgoing webhooks."""

import base64
import http.client
import json
import logging
import ssl
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable


HOST = "127.0.0.1"
PORT = 8081
MAX_REQUEST_BYTES = 1_048_576
MAX_TARGET_RESPONSE_BYTES = 65_536
TARGET_TIMEOUT_SECONDS = 10
TEAMS_CONFIG_PATH = Path(__file__).with_name("teams.json")

# Replace this value with the URL that must receive the mapped request.
TARGET_URL = ""

WEBHOOK_EVENTS = frozenset(
    {
        "RUN_STARTED",
        "RUN_COMPLETED",
        "RUN_FAILED",
        "RUN_CRASHED",
        "RUN_CANCELLED",
        "GATE_WAITING",
        "GATE_DECIDED",
        "WAITING_PUBLISH",
        "PUBLISH_STARTED",
        "PUBLISH_COMPLETED",
        "PUBLISH_FAILED",
    }
)

LOGGER = logging.getLogger(__name__)
LOGGER.addHandler(logging.NullHandler())

TARGET_SSL_CONTEXT = ssl.create_default_context()
TARGET_SSL_CONTEXT.check_hostname = False
TARGET_SSL_CONTEXT.verify_mode = ssl.CERT_NONE


@dataclass(frozen=True)
class ForwardResponse:
    status: int
    content_type: str
    body: bytes


class RequestError(ValueError):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


class TeamsConfigError(ValueError):
    """Raised when teams.json cannot be read or has an ambiguous structure."""


PEER = "20b35cace2d611ef"

# Both the target status and the Russian message status are derived from event.
EVENT_TO_TARGET = {
    "RUN_STARTED": "OK",
    "RUN_COMPLETED": "SUCCESS",
    "RUN_FAILED": "FAILURE",
    "RUN_CRASHED": "FAILURE",
    "RUN_CANCELLED": "ABORTED",
    "GATE_WAITING": "UNSTABLE",
    "GATE_DECIDED": "OK",
    "WAITING_PUBLISH": "OK",
    "PUBLISH_STARTED": "OK",
    "PUBLISH_COMPLETED": "SUCCESS",
    "PUBLISH_FAILED": "FAILURE",
}

EVENT_TO_RUSSIAN = {
    "RUN_STARTED": "запущен",
    "RUN_COMPLETED": "завершён успешно",
    "RUN_FAILED": "завершён с ошибкой",
    "RUN_CRASHED": "аварийно завершён",
    "RUN_CANCELLED": "отменён",
    "GATE_WAITING": "ожидает решения по гейту",
    "GATE_DECIDED": "решение по гейту принято",
    "WAITING_PUBLISH": "ожидает публикации",
    "PUBLISH_STARTED": "публикация начата",
    "PUBLISH_COMPLETED": "публикация завершена",
    "PUBLISH_FAILED": "ошибка публикации",
}

RUN_CONSOLE_URL = "http://myservice/#/run-console?runId="


def reject_duplicate_json_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise TeamsConfigError(f"Duplicate JSON key: {key!r}")
        result[key] = value
    return result


def load_teams_config(path: Path = TEAMS_CONFIG_PATH) -> dict[str, Any]:
    """Read and validate team membership configuration from disk."""
    config_path = Path(path)
    try:
        teams = json.loads(
            config_path.read_text(encoding="utf-8"),
            object_pairs_hook=reject_duplicate_json_keys,
        )
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as error:
        raise TeamsConfigError(f"Cannot read {config_path}: {error}") from error

    if not isinstance(teams, dict) or not teams:
        raise TeamsConfigError("Teams configuration must be a non-empty JSON object")

    projects_to_team: dict[str, str] = {}
    login_to_email: dict[str, str] = {}
    for team_name, team in teams.items():
        if not isinstance(team_name, str) or not team_name.strip():
            raise TeamsConfigError("Every team name must be a non-empty string")
        if not isinstance(team, dict):
            raise TeamsConfigError(f"Team {team_name!r} must be a JSON object")

        projects = team.get("projects")
        if not isinstance(projects, list) or not projects:
            raise TeamsConfigError(
                f"Team {team_name!r} must have a non-empty projects array"
            )
        team_projects: set[str] = set()
        for project in projects:
            if not isinstance(project, str) or not project.strip():
                raise TeamsConfigError(
                    f"Every project in team {team_name!r} must be a non-empty string"
                )
            if project in team_projects:
                raise TeamsConfigError(
                    f"Project {project!r} is duplicated in team {team_name!r}"
                )
            team_projects.add(project)
            previous_team = projects_to_team.get(project)
            if previous_team is not None:
                raise TeamsConfigError(
                    f"Project {project!r} belongs to both {previous_team!r} "
                    f"and {team_name!r}"
                )
            projects_to_team[project] = team_name

        members = team.get("members")
        if not isinstance(members, list) or not members:
            raise TeamsConfigError(
                f"Team {team_name!r} must have a non-empty members array"
            )
        team_logins: set[str] = set()
        for member in members:
            if not isinstance(member, dict):
                raise TeamsConfigError(
                    f"Every member in team {team_name!r} must be a JSON object"
                )
            login = member.get("login")
            email = member.get("email")
            if not isinstance(login, str) or not login.strip():
                raise TeamsConfigError(
                    f"Every member in team {team_name!r} must have a non-empty login"
                )
            if not isinstance(email, str) or not email.strip():
                raise TeamsConfigError(
                    f"Member {login!r} must have a non-empty email"
                )
            if login in team_logins:
                raise TeamsConfigError(
                    f"Member {login!r} is duplicated in team {team_name!r}"
                )
            team_logins.add(login)
            previous_email = login_to_email.get(login)
            if previous_email is not None and previous_email != email:
                raise TeamsConfigError(
                    f"Member {login!r} has conflicting emails "
                    f"{previous_email!r} and {email!r}"
                )
            login_to_email[login] = email

    return teams


def team_for_project(
    teams: dict[str, Any], project_name: Any
) -> tuple[str, dict[str, Any]] | None:
    if not isinstance(project_name, str):
        return None
    for team_name, team in teams.items():
        if project_name in team["projects"]:
            return team_name, team
    return None


def email_for_login(teams: dict[str, Any], login: Any) -> str | None:
    if not isinstance(login, str):
        return None
    for team in teams.values():
        for member in team["members"]:
            if member["login"] == login:
                return member["email"]
    return None


def project_emails(teams: dict[str, Any], project_name: Any) -> list[str] | None:
    selected_team = team_for_project(teams, project_name)
    if selected_team is None:
        return None
    return [member["email"] for member in selected_team[1]["members"]]


def map_payload(
    incoming: dict[str, Any], teams: dict[str, Any]
) -> dict[str, Any]:
    """Build the target request body from an HG SDLC webhook payload."""
    # Fields currently sent by HookDispatchService in the incoming event payload:
    #
    # event            str       Webhook event name. One of: RUN_STARTED,
    #                            RUN_COMPLETED, RUN_FAILED, RUN_CRASHED,
    #                            RUN_CANCELLED, GATE_WAITING, GATE_DECIDED,
    #                            WAITING_PUBLISH, PUBLISH_STARTED,
    #                            PUBLISH_COMPLETED, PUBLISH_FAILED.
    # runId            UUID      Run identifier.
    # runStatus        str|null  Current run status; ignored by this adapter.
    # flowId           str       Canonical flow name stored in the run.
    # projectName      str|null  Project name.
    # publishMode      str|null  Publication mode.
    # prCommitStrategy str       PR commit strategy; this field is omitted when
    #                            the strategy is not configured.
    # targetBranch     str|null  Target repository branch.
    # workBranch       str|null  Working repository branch.
    # startedAt        str|null  Run start timestamp in ISO-8601 format.
    # finishedAt       str|null  Run finish timestamp in ISO-8601 format.
    # triggeredBy      str|null  User or actor that created the run.
    #
    project_name = incoming.get("projectName")
    event = incoming.get("event")
    triggered_by = incoming.get("triggeredBy")
    selected_team = team_for_project(teams, project_name)
    team_name = selected_team[0] if selected_team is not None else None
    triggered_by_email = email_for_login(teams, triggered_by)
    message = (
        f"Команда: {team_name}\n"
        f"Проект: {project_name}\n"
        f"Ветка: {incoming.get('workBranch')} → {incoming.get('targetBranch')}\n"
        f"Статус запуска: {EVENT_TO_RUSSIAN.get(event)}\n"
        f"Запущено пользователем: {triggered_by} ({triggered_by_email})\n"
        f"[Ссылка на запуск] ({RUN_CONSOLE_URL}{incoming.get('runId')})"
    )
    return {
        "peer": PEER,
        "status": EVENT_TO_TARGET.get(event),
        "text": base64.b64encode(message.encode("utf-8")).decode("ascii"),
        "url": f"{RUN_CONSOLE_URL}{incoming.get('runId')}&=/777/",
        "in_utf8": False,
        "to": project_emails(teams, project_name) or [],
    }


def forward_payload(
    target_url: str,
    payload: dict[str, Any],
    opener: Callable[..., Any] = urllib.request.urlopen,
) -> ForwardResponse:
    body = json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(
        target_url,
        data=body,
        headers={
            "Content-Type": "application/json",
            "Content-Length": str(len(body)),
            "User-Agent": "curl/7.76.1",
            "Accept": "*/*",
        },
        method="POST",
    )
    with opener(
        request,
        timeout=TARGET_TIMEOUT_SECONDS,
        context=TARGET_SSL_CONTEXT,
    ) as response:
        return ForwardResponse(
            status=response.status,
            content_type=response.headers.get_content_type(),
            body=response.read(MAX_TARGET_RESPONSE_BYTES),
        )


def json_response(status: int, message: str) -> ForwardResponse:
    return ForwardResponse(
        status=status,
        content_type="application/json",
        body=json.dumps({"message": message}).encode("utf-8"),
    )


def parse_content_length(value: str | None, maximum: int) -> int:
    if value is None:
        raise RequestError(411, "Content-Length is required")
    try:
        length = int(value)
    except ValueError as error:
        raise RequestError(400, "Content-Length must be an integer") from error
    if length < 0:
        raise RequestError(400, "Content-Length must not be negative")
    if length > maximum:
        raise RequestError(413, "Request body is too large")
    return length


def valid_contract(incoming: dict[str, Any], teams: dict[str, Any]) -> bool:
    event = incoming.get("event")
    run_id = incoming.get("runId")
    flow_id = incoming.get("flowId")
    project_name = incoming.get("projectName")
    if not isinstance(event, str) or event not in WEBHOOK_EVENTS:
        return False
    if not isinstance(run_id, str):
        return False
    try:
        uuid.UUID(run_id)
    except ValueError:
        return False
    required_strings = (
        flow_id,
        incoming.get("workBranch"),
        incoming.get("targetBranch"),
        incoming.get("triggeredBy"),
    )
    return (
        all(isinstance(value, str) and bool(value.strip()) for value in required_strings)
        and project_emails(teams, project_name) is not None
        and email_for_login(teams, incoming.get("triggeredBy")) is not None
    )


def process_webhook(
    path: str,
    body: bytes,
    target_url: str,
    opener: Callable[..., Any] = urllib.request.urlopen,
    teams_config_path: Path = TEAMS_CONFIG_PATH,
) -> ForwardResponse:
    if path != "/webhook":
        return json_response(404, "Not found")
    if not target_url:
        return json_response(503, "TARGET_URL is not configured")

    try:
        incoming = json.loads(body)
    except (json.JSONDecodeError, UnicodeDecodeError):
        return json_response(400, "Request body must be valid JSON")
    if not isinstance(incoming, dict):
        return json_response(400, "Request body must be a JSON object")
    try:
        teams = load_teams_config(teams_config_path)
    except TeamsConfigError:
        LOGGER.exception("Teams configuration is unavailable")
        return json_response(503, "Teams configuration is unavailable")
    if not valid_contract(incoming, teams):
        return json_response(400, "Request body does not match the webhook contract")

    try:
        return forward_payload(target_url, map_payload(incoming, teams), opener=opener)
    except (
        urllib.error.URLError,
        http.client.HTTPException,
        OSError,
        TimeoutError,
        ValueError,
    ):
        LOGGER.exception("Target request failed")
        return json_response(502, "Target request failed")


class NotificationServer(ThreadingHTTPServer):
    target_url: str


class WebhookHandler(BaseHTTPRequestHandler):
    server: NotificationServer

    def do_POST(self) -> None:
        try:
            content_length = parse_content_length(
                self.headers.get("Content-Length"), MAX_REQUEST_BYTES
            )
        except RequestError as error:
            response = json_response(error.status, str(error))
        else:
            body = self.rfile.read(content_length)
            response = process_webhook(
                self.path,
                body,
                self.server.target_url,
            )
        self.send_response(response.status)
        self.send_header("Content-Type", response.content_type)
        self.send_header("Content-Length", str(len(response.body)))
        self.end_headers()
        self.wfile.write(response.body)


def create_server(
    host: str,
    port: int,
    target_url: str,
) -> NotificationServer:
    server = NotificationServer((host, port), WebhookHandler)
    server.target_url = target_url
    return server


def main() -> None:
    logging.basicConfig(level=logging.INFO)
    server = create_server(HOST, PORT, TARGET_URL)
    print(f"Notification adapter listening on http://{HOST}:{PORT}/webhook")
    server.serve_forever()


if __name__ == "__main__":
    main()
