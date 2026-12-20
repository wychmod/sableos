"""Time real loopback requests to a disposable SQLite node. Python 3.9+, JDK 21."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hashlib
from http.client import HTTPConnection
import json
import math
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import subprocess
import tempfile
from threading import Barrier
import time

from verify import AGENT, check, java_executable

AGENTS = [f"probe-{n:02d}" for n in range(10)]
USERS = 100


def stats(samples):
    ordered = sorted(samples)
    return {k: round(ordered[math.ceil(len(ordered) * p) - 1], 3)
            for k, p in (("p50", .50), ("p99", .99), ("max", 1.0))}


def exercise(port, token, seconds, log, work):
    def call(client, path, payload=None):
        body = None if payload is None else json.dumps(payload).encode()
        t0 = time.perf_counter_ns()
        client.request("GET" if body is None else "POST", "/api/v1/" + path, body,
                       {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        response = client.getresponse()
        raw = response.read()
        ms = (time.perf_counter_ns() - t0) / 1e6
        check(response.status == 200, f"{path} HTTP {response.status}")
        obj = json.loads(raw)
        check(obj["code"] == 0, f"{path} code {obj['code']}")
        return obj["data"], ms

    def create(client, agent):
        data, ms = call(client, "sessions", {"profile": agent, "newConversation": True})
        return data["id"], ms

    def send(client, session):
        data, ms = call(client, "sessions/" + session + "/messages", {"content": "记住：稳定性测试"})
        check("mock" in data["reply"], "unexpected reply")
        return ms

    with closing(HTTPConnection("127.0.0.1", port, timeout=60)) as client:
        for agent in AGENTS:
            send(client, create(client, agent)[0])

    ready = Barrier(USERS, timeout=60)
    run = Barrier(USERS, timeout=90)

    def user(n):
        with closing(HTTPConnection("127.0.0.1", port, timeout=60)) as client:
            call(client, "health")
            ready.wait()
            sid, ms = create(client, AGENTS[n % len(AGENTS)])
            run.wait()
            return sid, ms, send(client, sid)

    with ThreadPoolExecutor(max_workers=USERS) as pool:
        results = list(pool.map(user, range(USERS)))
    check(len({r[0] for r in results}) == USERS, "session reuse")
    creation = stats([r[1] for r in results])
    log("concurrency", count=USERS, creationMs=creation, runMs=stats([r[2] for r in results]),
        creationSamplesMs=[round(r[1], 3) for r in results])

    start = time.monotonic()
    deadline = start + seconds
    samples, rounds = [], 0
    while True:
        due = min(deadline, start + 60 * rounds)
        time.sleep(max(0, due - time.monotonic()))
        check(time.monotonic() - due < 30, "monitor gap over 30 seconds")
        times = []
        with closing(HTTPConnection("127.0.0.1", port, timeout=60)) as client:
            for agent in AGENTS:
                sid, _ = create(client, agent)
                times.append(send(client, sid))
        samples.extend(times)
        rounds += 1
        log("round", number=rounds, elapsed=round(time.monotonic() - start, 2),
            runMs=[round(ms, 3) for ms in times])
        if due == deadline:
            break

    sessions = USERS + (rounds + 1) * len(AGENTS)
    with closing(sqlite3.connect(work / ".sableos/sableos.db")) as db:
        rows = [db.execute("SELECT COUNT(*) FROM " + table).fetchone()[0]
                for table in ("sessions", "llm_calls", "tool_invocations")]
    check(rows == [sessions, 2 * sessions, sessions], f"audit counts {rows}")
    log("summary", seconds=seconds, rounds=rounds, counts=rows, creationMs=creation,
        sequentialRunMs=stats(samples), fourHours=seconds >= 14400,
        creationUnder200=creation["p99"] < 200, allSequentialRunsUnder50=max(samples) < 50)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("output", type=Path, help="New JSONL report outside the workspace")
    parser.add_argument("--seconds", type=int, default=14400)
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    check(args.seconds >= 0, "negative duration")
    with args.output.open("x", encoding="utf-8") as report, tempfile.TemporaryDirectory() as tmp:
        def log(event, **data):
            print(json.dumps(dict(event=event, unix=time.time(), **data)), file=report, flush=True)
            print(event, data.get("number", ""), flush=True)

        work = Path(tmp)
        for name in AGENTS:
            agent = work / ".sableos/agents" / name
            agent.mkdir(parents=True)
            (agent / "AGENT.md").write_text(AGENT.replace("mock-agent", name), encoding="utf8")
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        token = secrets.token_hex(24)
        env = {k: v for k, v in os.environ.items()
               if not k.upper().startswith(("SABLEOS_", "SERVER_", "SPRING_", "WORKSPACE_"))}
        env.update(SABLEOS_PROVIDERS_0_NAME="mock", SABLEOS_PROVIDERS_0_TYPE="mock",
                   SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(port),
                   SABLEOS_SANDBOX_ADMIN_ENABLED="false", SABLEOS_SECURITY_TOKENS_0_ID="probe",
                   SABLEOS_SECURITY_TOKENS_0_TOKEN=token)
        log("start", jar=jar.name, sha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
            seconds=args.seconds, agents=AGENTS)
        with (work / "node.log").open("wb") as output:
            server = subprocess.Popen([java_executable(), "-Xmx768m", "-Dfile.encoding=UTF-8",
                                       "-jar", str(jar), "serve"], cwd=work, env=env,
                                      stdout=output, stderr=subprocess.STDOUT)
            try:
                for _ in range(120):
                    check(server.poll() is None, "server exited")
                    try:
                        with socket.create_connection(("127.0.0.1", port), timeout=2):
                            break
                    except OSError:
                        time.sleep(1)
                else:
                    raise TimeoutError("startup timed out")
                exercise(port, token, args.seconds, log, work)
            except Exception as e:
                log("failure", reason=str(e).replace(token, "***"))
                raise
            finally:
                server.terminate()
                try:
                    server.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()


if __name__ == "__main__":
    main()
