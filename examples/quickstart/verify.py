"""Run a release JAR in a disposable workspace, with only the built-in mock provider."""
import argparse
import json
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from contextlib import closing

AGENT = """---
name: mock-agent
provider:
  name: mock
  model: mock-model
tools: [save_memory]
---
只用于本地验证。
"""


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def java_executable():
    executable = "java"
    if os.name == "nt":
        # Oracle's javapath launcher spawns a second process. Manage the JVM itself
        # so terminating the service also releases its port and SQLite handles.
        settings = subprocess.run(["java", "-XshowSettings:properties", "-version"],
                                  capture_output=True, text=True, errors="replace",
                                  check=True, timeout=20).stderr
        home = next(line.split("=", 1)[1].strip() for line in settings.splitlines()
                    if line.strip().startswith("java.home ="))
        executable = str(Path(home) / "bin" / "java.exe")
    return executable


def verify(jar, work):
    java = [java_executable(), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8", "-jar", str(jar)]
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    token = secrets.token_hex(24)
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(("SABLEOS_", "SPRING_", "SERVER_", "WORKSPACE_"))}
    env.update(SABLEOS_PROVIDERS_0_NAME="mock", SABLEOS_PROVIDERS_0_TYPE="mock",
               SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(port),
               SABLEOS_SANDBOX_ADMIN_ENABLED="false",
               SABLEOS_SECURITY_TOKENS_0_ID="smoke", SABLEOS_SECURITY_TOKENS_0_TOKEN=token)

    def cli(*args, expected=0):
        proc = subprocess.run(java + list(args), cwd=work, env=env, input="/quit\n",
                              text=True, encoding="utf-8", errors="replace",
                              capture_output=True, timeout=120)
        check(proc.returncode == expected,
              f"{args[0]} exited {proc.returncode}\n{proc.stderr[-1800:].replace(token, '***')}")
        return proc.stdout, proc.stderr

    version = cli("--version")[0].strip()
    check(version == "SableOS 0.2.0", f"Unexpected version {version!r}")
    cli("init")
    agent = work / ".sableos/agents/mock-agent"
    agent.mkdir()
    (agent / "AGENT.md").write_text(AGENT, encoding="utf-8")
    out, err = cli("chat", "--profile", "missing", expected=2)
    check("已连接 Agent" not in out and "未注册" in err, "Missing agent accepted")
    out, _ = cli("run", "-a", "mock-agent", "-m", "记住：本地测试", "--output", "json2")
    result = json.loads(out)
    check(result["status"] == "COMPLETED" and result["summary"]["toolExecutedCount"] == 1,
          "Unexpected CLI outcome")
    print(version, "CLI COMPLETED, tools=1", flush=True)

    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(path, payload=None, auth=False, expected=200):
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = "Bearer " + token
        body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{port}" + path, body, headers)
        try:
            response = http.open(req, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            check(response.status == expected, f"{path} returned {response.status}")
            data = response.read()
            if path.startswith(("/api/", "/v3/")):
                return json.loads(data)
            check(b"<html" in data, f"Invalid HTML at {path}")

    with (work / "serve.log").open("wb") as log:
        server = subprocess.Popen(java + ["serve"], cwd=work, env=env,
                                  stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline:
                check(server.poll() is None, "serve exited before readiness")
                try:
                    health = request("/api/v1/health")
                    if health["data"]["status"] == "ok":
                        break
                except OSError:
                    pass
                time.sleep(0.5)
            else:
                raise TimeoutError("No healthy server in 120s")
            request("/admin/")
            request("/swagger-ui.html")
            paths = request("/v3/api-docs")["paths"]
            check("/api/v1/sessions" in paths, "Session API missing")
            payload = {"profile": "mock-agent"}
            request("/api/v1/sessions", payload, expected=401)
            sid = request("/api/v1/sessions", payload, auth=True)["data"]["id"]
            reply = request(f"/api/v1/sessions/{sid}/messages",
                            {"content": "记住：我喜欢美式咖啡"}, auth=True)
            check(reply["code"] == 0 and reply["data"]["reply"], "Web message failed")
            content = request("/api/v1/agents/mock-agent/memory", auth=True)["data"]["content"]
            check("本地测试" in content and "我喜欢美式咖啡" in content, "Memory mismatch")
            print(f"Web 401 -> 200, memory OK, OpenAPI paths={len(paths)}", flush=True)
        finally:
            server.terminate()
            try:
                server.wait(timeout=15)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()

    # Check persisted rows after shutdown, including Windows file handle release.
    with closing(sqlite3.connect(work / ".sableos/sableos.db")) as db:
        for session in (result["sessionId"], sid):
            llm = db.execute("SELECT COUNT(*) FROM llm_calls WHERE session_id=?",
                             (session,)).fetchone()[0]
            tools = db.execute("SELECT COUNT(*) FROM tool_invocations WHERE session_id=?",
                               (session,)).fetchone()[0]
            check((llm, tools) == (2, 1), f"Audit mismatch {llm}, {tools}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="sableos-") as folder:
        verify(args.jar.resolve(strict=True), Path(folder))

    print("PASS: 2 sessions, each with 2 llm_calls and 1 tool_invocations row")
