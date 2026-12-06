"""Deterministic external ACP peer for the lab's YAML integration checks."""

import hashlib
import json
import os
import re
import sys
import uuid
from pathlib import Path


class Agent:
    def __init__(self):
        self.sessions = {}

    def dispatch(self, method, params):
        if method == "initialize":
            return {"protocolVersion": 1, "agentCapabilities": {"loadSession": True}}
        if method in {"session/new", "session/load"}:
            session = params.get("sessionId") or str(uuid.uuid4())
            if method == "session/new":
                self.journal(session, "new")
            else:
                if not self.history(session).exists():
                    raise ValueError("Unknown saved session")
                self.journal(session, "load")
            self.sessions[session] = Path(params["cwd"])
            return {"sessionId": session, "models": {
                "availableModels": [{"modelId": "lab-fixture", "name": "Lab fixture"}],
                "currentModelId": "lab-fixture",
            }}
        if method == "qwen/status/session/tasks":
            return {"v": 1, "sessionId": params["sessionId"], "tasks": []}
        if method == "session/set_model":
            if params["modelId"] != "lab-fixture":
                raise ValueError("Unknown fixture model")
            return {}
        if method == "session/cancel":
            return {}
        if method == "session/prompt":
            return self.prompt(params)
        raise ValueError(f"Unsupported method {method}")

    def prompt(self, params):
        session = params["sessionId"]
        root = self.sessions[session]
        text = "\n".join(block["text"] for block in params["prompt"] if block["type"] == "text")
        self.journal(session, "prompt")
        if "LAB_ACTION=assistant_probe" in text:
            self.reply(session, "Assistant workspace: " + str(root))
            self.journal(session, "completed")
            return {"stopReason": "end_turn"}
        if "LAB_ACTION=seed_requirements" in text:
            if "fixture-question" in text and "\nLAB_CLARIFICATION_ANSWER\n" not in text:
                self.reply(session, json.dumps({"kind": "needs_clarification", "questionKey": "fixture-question",
                                                "questionText": "Какое поведение нужно проверить?"}))
                return {"stopReason": "end_turn"}
            output = re.search(r"^- (\.hgsdlc/nodes/ai1/attempt-\d+/requirements\.md)$", text, re.MULTILINE)
            if output is None:
                raise ValueError("The runtime did not declare the AI1 output path")
            (root / output[1]).write_bytes(b"# Requirements\n")
        elif "LAB_ACTION=hash_requirements" in text:
            payload = (root / ".hgsdlc/nodes/requirements/attempt-1/requirements.md").read_bytes()
            digest = hashlib.sha256(payload).hexdigest()
            result = root / "app/src/result.txt"
            result.parent.mkdir(parents=True, exist_ok=True)
            revision = 2 if "revision=2" in text else 1
            result.write_bytes(f"requirements-sha256={digest}\nrevision={revision}\n".encode())
        else:
            raise ValueError("The YAML did not supply a fixture instruction")
        self.reply(session, "Wrote artifact.")
        self.journal(session, "completed")
        return {"stopReason": "end_turn"}

    @staticmethod
    def reply(session, text):
        emit({"method": "session/update", "params": {"sessionId": session, "update": {
            "sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": text},
        }}})

    @staticmethod
    def history(session):
        root = Path(os.environ["LAB_AGENT_HISTORY"])
        root.mkdir(parents=True, exist_ok=True)
        return root / (str(uuid.UUID(session)) + ".jsonl")

    def journal(self, session, event):
        with self.history(session).open("a", encoding="utf-8") as journal:
            journal.write(json.dumps({"event": event, "pid": os.getpid()}) + "\n")


def emit(message):
    print(json.dumps({"jsonrpc": "2.0", **message}), flush=True)


if __name__ == "__main__":
    agent = Agent()
    for line in sys.stdin:
        request = json.loads(line)
        try:
            result = agent.dispatch(request["method"], request.get("params", {}))
        except (OSError, ValueError, KeyError) as error:
            if "id" in request:
                emit({"id": request["id"], "error": {"code": -32603, "message": str(error)}})
        else:
            if "id" in request:
                emit({"id": request["id"], "result": result})
