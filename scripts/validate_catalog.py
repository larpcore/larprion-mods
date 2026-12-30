#!/usr/bin/env python3
"""Validate catalog.json without external dependencies."""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / "catalog.json"

ID_RE = re.compile(r"^[a-z0-9]+(?:-[a-z0-9]+)*$")
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
ALLOWED_INSTALL = {"archive", "installer", "strip_root", "entry", "arguments", "target"}


def fail(message: str) -> None:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def require(condition: bool, message: str) -> None:
    if not condition:
        fail(message)


def validate_tool(tool: dict, index: int) -> None:
    where = f"tools[{index}]"
    require(isinstance(tool, dict), f"{where}: must be an object")
    for key in ("id", "title", "game", "version", "description", "asset", "install"):
        require(key in tool, f"{where}: missing '{key}'")
    require(ID_RE.match(tool["id"]) is not None, f"{where}: invalid id")
    require(isinstance(tool["title"], str) and tool["title"], f"{where}: title must be non-empty")
    require(isinstance(tool["version"], str) and tool["version"], f"{where}: version must be non-empty")

    game = tool["game"]
    require(isinstance(game, dict), f"{where}: game must be an object")
    require(isinstance(game.get("title"), str) and game["title"], f"{where}: game.title required")
    if "executables" in game:
        require(
            isinstance(game["executables"], list)
            and all(isinstance(x, str) and x for x in game["executables"]),
            f"{where}: game.executables must be a list of names",
        )

    asset = tool["asset"]
    require(isinstance(asset, dict), f"{where}: asset must be an object")
    urls = asset.get("urls")
    require(
        isinstance(urls, list) and len(urls) > 0 and all(isinstance(u, str) for u in urls),
        f"{where}: asset.urls must be a non-empty list",
    )
    for url in urls:
        require(url.startswith("https://"), f"{where}: asset URL must use https: {url}")
    require(isinstance(asset.get("size"), int) and asset["size"] > 0, f"{where}: asset.size must be > 0")
    require(
        isinstance(asset.get("sha256"), str) and SHA_RE.match(asset["sha256"]) is not None,
        f"{where}: asset.sha256 must be 64 lowercase hex characters",
    )
    require(asset.get("format") in ("zip", "tzst"), f"{where}: asset.format must be zip or tzst")

    install = tool["install"]
    require(isinstance(install, dict), f"{where}: install must be an object")
    require(install.get("type") in ("archive", "installer"), f"{where}: install.type invalid")
    extra = set(install) - ALLOWED_INSTALL
    require(not extra, f"{where}: unknown install keys: {sorted(extra)}")


def main() -> None:
    require(CATALOG.is_file(), "catalog.json not found")
    try:
        catalog = json.loads(CATALOG.read_text())
    except json.JSONDecodeError as exc:
        fail(f"catalog.json is not valid JSON: {exc}")

    require(isinstance(catalog, dict), "catalog must be an object")
    require(catalog.get("schema") == 1, "schema must be 1")
    require(
        isinstance(catalog.get("updated"), str) and DATE_RE.match(catalog["updated"]) is not None,
        "updated must be YYYY-MM-DD",
    )
    tools = catalog.get("tools")
    require(isinstance(tools, list), "tools must be a list")
    seen = set()
    for i, tool in enumerate(tools):
        validate_tool(tool, i)
        require(tool["id"] not in seen, f"duplicate tool id: {tool['id']}")
        seen.add(tool["id"])

    print(f"catalog.json OK ({len(tools)} tool(s))")


if __name__ == "__main__":
    main()
