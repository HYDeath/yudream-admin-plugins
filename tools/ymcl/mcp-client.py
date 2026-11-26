#!/usr/bin/env python3
"""YMCL MCP transport/upload helper. Python 3.11+, no third party dependencies.

Credentials stay in an existing Codex MCP configuration (or its env reference).
The stdio bridge disables HTTP proxies and preserves TLS/SNI with --resolve.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import socket
import sys
import tomllib
import urllib.error
import urllib.parse
import urllib.request


class Client:
    def __init__(self, config_server, module="ymcl-adapter", resolve=None):
        config = Path(os.environ.get("CODEX_HOME", str(Path.home() / ".codex"))) / "config.toml"
        server = tomllib.loads(config.read_text())["mcp_servers"][config_server]
        parsed = urllib.parse.urlsplit(server["url"])
        if parsed.scheme != "https" or parsed.username or parsed.password:
            raise ValueError("Expected a credential-free HTTPS MCP URL")
        self.url = urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, "/api/mcp/" + module, "", ""))
        if resolve:
            host, address = resolve.split("=", 1)
            if host.lower() != parsed.hostname.lower():
                raise ValueError("--resolve must match the configured endpoint host")
            original = socket.getaddrinfo
            socket.getaddrinfo = lambda name, port, *args, **kwargs: original(
                address if str(name).lower() == host.lower() else name, port, *args, **kwargs)
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        self.headers.update(server.get("http_headers", {}))
        for key, env in server.get("env_http_headers", {}).items():
            if os.environ.get(env):
                self.headers[key] = os.environ[env]
        env = server.get("bearer_token_env_var")
        if env and os.environ.get(env):
            self.headers["Authorization"] = "Bearer " + os.environ[env]
        self.counter = 0

    def forward(self, message):
        request = urllib.request.Request(self.url, json.dumps(message).encode(), self.headers, method="POST")
        try:
            with self.opener.open(request, timeout=55) as response:
                if response.headers.get("Mcp-Session-Id"):
                    self.headers["Mcp-Session-Id"] = response.headers["Mcp-Session-Id"]
                if "id" not in message or response.status == 202:
                    return None
                if "text/event-stream" in response.headers.get("Content-Type", ""):
                    data = []
                    for raw in response:
                        line = raw.decode().rstrip("\r\n")
                        if line.startswith("data:"):
                            data.append(line[5:].lstrip())
                        elif not line and data:
                            result = json.loads("\n".join(data))
                            data = []
                            if result.get("id") == message["id"]:
                                return result
                    raise RuntimeError("Missing MCP response")
                return json.load(response)
        except urllib.error.HTTPError as error:
            raise RuntimeError("MCP HTTP " + str(error.code)) from None
        except urllib.error.URLError:
            raise RuntimeError("MCP connection failed") from None

    def rpc(self, method, params):
        self.counter += 1
        response = self.forward({"jsonrpc": "2.0", "id": self.counter, "method": method, "params": params})
        if "error" in response:
            raise RuntimeError("MCP protocol error " + str(response["error"].get("code")))
        return response["result"]

    def initialize(self):
        result = self.rpc("initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                                       "clientInfo": {"name": "ymcl-release-client", "version": "1.0"}})
        self.headers["MCP-Protocol-Version"] = result["protocolVersion"]
        self.forward({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def call(self, name, arguments):
        result = self.rpc("tools/call", {"name": name, "arguments": arguments})
        if result.get("isError"):
            raise RuntimeError("MCP tool failed: " + " ".join(
                item.get("text", "") for item in result.get("content", []) if item.get("type") == "text"))
        if "structuredContent" in result:
            return result["structuredContent"]
        for item in result.get("content", []):
            if item.get("type") == "text":
                text = item["text"]
                for start, ch in enumerate(text):
                    if ch == "{":
                        try:
                            return json.JSONDecoder().raw_decode(text[start:])[0]
                        except ValueError:
                            pass
        raise RuntimeError("Missing structured tool result")

    def upload(self, path, resume=None):
        digest = hashlib.sha256()
        with path.open("rb") as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b""):
                digest.update(chunk)
        size = path.stat().st_size
        status = self.call("ymcl_upload_status", {"uploadId": resume}) if resume else self.call("ymcl_upload_begin", {
            "filename": path.name, "totalBytes": size, "sha256": digest.hexdigest()})
        if status["sha256"] != digest.hexdigest() or status["totalBytes"] != size:
            raise ValueError("Resume file does not match the original upload")
        upload_id = status["uploadId"]
        print("uploadId=" + upload_id, file=sys.stderr, flush=True)
        with path.open("rb") as source:
            source.seek(status["receivedBytes"])
            while chunk := source.read(status["chunkBytes"]):
                status = self.call("ymcl_upload_chunk", {"uploadId": upload_id,
                    "offset": source.tell() - len(chunk), "contentBase64": base64.b64encode(chunk).decode()})
        return status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config-server", default="yudream-mcpanel")
    parser.add_argument("--module", default="ymcl-adapter")
    parser.add_argument("--resolve", help="endpoint.hostname=LAN_IP; keeps TLS verification and bypasses proxies")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("serve", help="Transparent MCP stdio bridge for Codex")
    commands.add_parser("list", help="List tools")
    call = commands.add_parser("call", help="Call a tool; arguments JSON from stdin")
    call.add_argument("name")
    upload = commands.add_parser("upload", help="Upload a file, then publish using the returned uploadId")
    upload.add_argument("path", type=Path)
    upload.add_argument("--resume", help="Previously returned uploadId")
    args = parser.parse_args()
    client = Client(args.config_server, args.module, args.resolve)
    if args.command == "serve":
        for line in sys.stdin:
            message = json.loads(line)
            try:
                response = client.forward(message)
            except Exception as error:
                response = {"jsonrpc": "2.0", "id": message.get("id"), "error": {"code": -32603, "message": str(error)}}
            if "id" in message and response is not None:
                print(json.dumps(response, ensure_ascii=False), flush=True)
        return
    client.initialize()
    if args.command == "list":
        result = client.rpc("tools/list", {})
    elif args.command == "upload":
        result = client.upload(args.path, args.resume)
    else:
        result = client.call(args.name, json.load(sys.stdin))
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
