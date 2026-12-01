"""Fetch GitHub repository rankings directly or serve the fixed github_daily MCP tool."""

import argparse
from datetime import datetime, timedelta, timezone
import json
import os
import sys
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener


API = "https://api.github.com/search/repositories"
SHANGHAI = timezone(timedelta(hours=8))
HEADERS = {"User-Agent": "sableos-lesson31", "Accept": "application/vnd.github+json"}
TOOL = {
    "name": "github_daily",
    "description": "取得北京时间今日、本月及本月 AI 新项目的 GitHub 数据",
    "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False},
}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, new_url):
        return None


def search(day, qualifier=""):
    query = {"q": f"created:>={day}{qualifier}", "sort": "stars", "per_page": 5}
    headers = HEADERS.copy()
    token = os.getenv("SABLEOS_GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = Request(f"{API}?{urlencode(query)}", headers=headers)
    try:
        with build_opener(NoRedirect()).open(request, timeout=8) as response:
            items = json.load(response)["items"]
    except HTTPError as error:
        if error.code == 429 or (
            error.code == 403
            and (error.headers.get("X-RateLimit-Remaining") == "0" or error.headers.get("Retry-After"))
        ):
            raise OSError("GitHub Search API 已限流，请等到额度恢复后再运行。") from error
        raise
    return [
        {
            "name": item["full_name"],
            "stars": item["stargazers_count"],
            "description": (item["description"] or "")[:100],
            "url": item["html_url"],
        }
        for item in items
    ]


def start_in_utc(day):
    return datetime(day.year, day.month, day.day, tzinfo=SHANGHAI).astimezone(
        timezone.utc
    ).strftime("%Y-%m-%dT%H:%M:%SZ")


def rankings():
    today = datetime.now(SHANGHAI).date()
    today_start = start_in_utc(today)
    month_start = start_in_utc(today.replace(day=1))
    month = search(month_start)
    return {
        "date": today.isoformat(),
        "today": month if today_start == month_start else search(today_start),
        "month": month,
        "ai": search(month_start, " topic:ai"),
    }


def respond(request):
    method = request.get("method")
    params = request.get("params", {})
    if method == "initialize":
        return {
            "protocolVersion": params["protocolVersion"],
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "sableos-github-daily", "version": "1.0.0"},
        }
    if method == "ping":
        return {}
    if method == "tools/list":
        return {"tools": [TOOL]}
    if method == "tools/call" and params.get("name") == TOOL["name"]:
        if params.get("arguments", {}):
            raise ValueError("github_daily does not accept arguments")
        try:
            output = json.dumps(rankings(), ensure_ascii=False)
            return {"content": [{"type": "text", "text": output}]}
        except (OSError, ValueError, KeyError) as error:
            return {"content": [{"type": "text", "text": str(error)}], "isError": True}
    raise LookupError("Method or tool not found")


def serve():
    for line in sys.stdin:
        request_id = None
        try:
            request = json.loads(line)
            if "id" not in request:
                continue
            request_id = request["id"]
            payload = {"result": respond(request)}
        except ValueError as error:
            payload = {"error": {"code": -32602, "message": str(error)}}
        except LookupError as error:
            payload = {"error": {"code": -32601, "message": str(error)}}
        reply = {"jsonrpc": "2.0", "id": request_id, **payload}
        print(json.dumps(reply, ensure_ascii=True), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mcp", action="store_true")
    if parser.parse_args().mcp:
        serve()
    else:
        print(json.dumps(rankings(), ensure_ascii=True))
