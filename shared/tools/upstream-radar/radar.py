#!/usr/bin/env python3
"""
ganvivo 上游雷达 (Upstream Radar)
---------------------------------
全仓模块（上游二改 + 原创参考仓 + 设备原生安装模块 + 底座框架）的上游版本/提交巡检、
差异提取、参考仓同步与只读设备对账工具。

严守 AGENTS.md 红线：
- 所有输出与缓存仅落本机 cache/upstream-radar/（可通过 LAB_CACHE 覆盖）
- 设备快照严格只读（管道直拉，绝不向手机写入任何临时文件）
- 绝不打印任何 API Token
"""

from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import re
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

try:
    import requests as _requests
except ImportError:
    _requests = None

_THREAD_LOCAL = threading.local()


def _get_session():
    if _requests is None:
        return None
    sess = getattr(_THREAD_LOCAL, "session", None)
    if sess is None:
        sess = _requests.Session()
        adapter = _requests.adapters.HTTPAdapter(pool_connections=16, pool_maxsize=16)
        sess.mount("https://", adapter)
        sess.mount("http://", adapter)
        _THREAD_LOCAL.session = sess
    return sess

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
if hasattr(sys.stderr, "reconfigure"):
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parents[2]
DEFAULT_REGISTRY = SCRIPT_DIR / "registry.json"
CACHE_ROOT = Path(os.environ.get("LAB_CACHE") or (REPO_ROOT / "cache")) / "upstream-radar"
FORKS_ROOT = Path(os.environ.get("FORKS_DIR") or (REPO_ROOT / "forks"))
DEFAULT_FALLBACK_LSPD_DB = Path(os.environ.get("LAB_CACHE") or (REPO_ROOT / "cache")) / "scratch" / "lspd_modules_config_ro.db"

USER_AGENT = "ganvivo-upstream-radar/1.0"
HTTP_TIMEOUT = 15

CATEGORY_LABELS = {
    "upstream-derived": "一、上游二改模块 (upstream-derived)",
    "original-reference": "二、原创/融合参考上游 (original-reference)",
    "native-installed": "三、设备原生安装模块 (native-installed)",
    "framework-infra": "四、框架与底层底座 (framework-infra)",
}

STATUS_ORDER = {
    "UPDATE_RELEASE": 0,
    "UPDATE_PRERELEASE": 1,
    "UPDATE_COMMITS": 2,
    "ERROR": 3,
    "MANUAL": 4,
    "UP_TO_DATE": 5,
}

STATUS_BADGE = {
    "UPDATE_RELEASE": "🔴 新发行版",
    "UPDATE_PRERELEASE": "🟠 新预览版",
    "UPDATE_COMMITS": "🟡 有新提交",
    "UP_TO_DATE": "🟢 已对齐",
    "MANUAL": "⚪ 手动渠道",
    "ERROR": "⚠️ 查询异常",
}


def get_github_token() -> str:
    for key in ("GH_TOKEN", "GITHUB_TOKEN"):
        val = os.environ.get(key, "").strip()
        if val:
            return val
    try:
        out = subprocess.check_output(
            ["gh", "auth", "token"],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=6,
        ).strip()
        if out:
            return out
    except Exception:
        pass
    return ""


def http_json(url: str, headers: dict[str, str] | None = None, timeout: int = HTTP_TIMEOUT) -> tuple[int, Any, str | None]:
    req_headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    sess = _get_session()
    if sess is not None:
        try:
            resp = sess.get(url, headers=req_headers, timeout=(6, timeout))
            if resp.status_code >= 400:
                body = resp.text[:200] if resp.status_code != 404 else ""
                return resp.status_code, None, f"HTTP {resp.status_code}: {resp.reason}" + (f" ({body})" if body else "")
            return resp.status_code, resp.json(), None
        except Exception as e:
            return 0, None, str(e)
    req = urllib.request.Request(url, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw), None
    except urllib.error.HTTPError as e:
        body = ""
        try:
            body = e.read().decode("utf-8", errors="replace")[:200]
        except Exception:
            pass
        return e.code, None, f"HTTP {e.code}: {e.reason}" + (f" ({body})" if body and e.code != 404 else "")
    except Exception as e:
        return 0, None, str(e)


def http_text(url: str, headers: dict[str, str] | None = None, timeout: int = 30) -> tuple[int, str, str | None]:
    req_headers = {"User-Agent": USER_AGENT}
    if headers:
        req_headers.update(headers)
    sess = _get_session()
    if sess is not None:
        try:
            resp = sess.get(url, headers=req_headers, timeout=(6, timeout))
            if resp.status_code >= 400:
                return resp.status_code, "", f"HTTP {resp.status_code}: {resp.reason}"
            return resp.status_code, resp.text, None
        except Exception as e:
            return 0, "", str(e)
    req = urllib.request.Request(url, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace"), None
    except urllib.error.HTTPError as e:
        return e.code, "", f"HTTP {e.code}: {e.reason}"
    except Exception as e:
        return 0, "", str(e)


def norm_ver(v: str | None) -> str:
    if not v:
        return ""
    s = v.strip()
    if s.lower().startswith("v") and len(s) > 1 and s[1].isdigit():
        s = s[1:]
    return s


def parse_xposed_tag(tag: str) -> tuple[int | None, str]:
    """Parse Xposed-Modules-Repo tags like '22-2.10.0' or '2611282-1.9.2.261128'."""
    m = re.match(r"^(\d+)-(.+)$", (tag or "").strip())
    if m:
        return int(m.group(1)), m.group(2)
    return None, (tag or "").strip()


def version_tuple(v: str) -> tuple[int, ...] | None:
    nums = re.findall(r"\d+", norm_ver(v))
    if not nums:
        return None
    return tuple(int(x) for x in nums[:5])


def _is_pre_tag(v: str) -> bool:
    vl = norm_ver(v).lower()
    return any(k in vl for k in ("alpha", "beta", "rc", "dev", "preview", "snapshot"))


def _base_numeric_tuple(v: str) -> tuple[int, ...] | None:
    core = re.split(r"[-+]", norm_ver(v), maxsplit=1)[0]
    nums = re.findall(r"\d+", core)
    if not nums:
        return None
    return tuple(int(x) for x in nums[:5])


def is_newer_prerelease(pre_ver: str, base_ver: str | None, pre_vc: int | None = None, base_vc: int | None = None) -> bool:
    """Compare a prerelease against baseline: never re-flag a prerelease of an already-reviewed stable version."""
    if base_ver and not _is_pre_tag(base_ver):
        pt, bt = _base_numeric_tuple(pre_ver), _base_numeric_tuple(base_ver)
        if pt and bt and pt <= bt:
            return False
    return is_newer_version(pre_ver, base_ver, pre_vc, base_vc)


def is_newer_version(remote_ver: str, base_ver: str | None, remote_vc: int | None = None, base_vc: int | None = None) -> bool:
    if remote_vc is not None and base_vc is not None:
        if remote_vc > base_vc:
            return True
        if remote_vc < base_vc:
            return False
        # same versionCode: only flag if versionName genuinely differs after normalization
        return bool(base_ver) and norm_ver(remote_ver) != norm_ver(base_ver)
    if not base_ver:
        return False
    rv, bv = norm_ver(remote_ver), norm_ver(base_ver)
    if rv == bv:
        return False
    rt, bt = version_tuple(rv), version_tuple(bv)
    if rt and bt:
        if rt > bt:
            return True
        if rt < bt:
            return False
        # Same numeric prefix (e.g. 3.12.0-dev.7 vs 3.12.0-dev.6 already handled above,
        # or 1.2.3 vs 1.2.3-alpha.1): stable beats prerelease
        r_pre = any(k in rv.lower() for k in ("alpha", "beta", "rc", "dev", "preview", "snapshot"))
        b_pre = any(k in bv.lower() for k in ("alpha", "beta", "rc", "dev", "preview", "snapshot"))
        if b_pre and not r_pre:
            return True
        if r_pre and not b_pre:
            return False
        return rv > bv
    return rv != bv


def load_registry(path: Path) -> dict[str, Any]:
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def save_registry(path: Path, data: dict[str, Any]) -> None:
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")


def load_device_state() -> dict[str, Any]:
    """Load read-only device state from cache/upstream-radar/device_state.json or fallback lspd DB."""
    state_file = CACHE_ROOT / "device_state.json"
    if state_file.exists():
        try:
            return json.loads(state_file.read_text(encoding="utf-8"))
        except Exception:
            pass

    db_candidates = [CACHE_ROOT / "device_lspd.db", DEFAULT_FALLBACK_LSPD_DB]
    for db_path in db_candidates:
        if db_path.exists():
            try:
                return parse_lspd_db(db_path)
            except Exception:
                pass
    return {"source": "none", "captured_at": None, "packages": {}}


def parse_lspd_db(db_path: Path) -> dict[str, Any]:
    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    cur = con.cursor()
    tables = {r[0] for r in cur.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    packages: dict[str, Any] = {}
    if "modules_state" in tables:
        rows = cur.execute(
            """
            SELECT m.module_pkg_name,
                   COALESCE(ms.enabled, -1) AS enabled,
                   GROUP_CONCAT(s.app_pkg_name, ',') AS scopes
            FROM modules m
            LEFT JOIN modules_state ms ON m.module_pkg_name = ms.module_pkg_name
            LEFT JOIN scope s ON m.module_pkg_name = s.module_pkg_name
            GROUP BY m.module_pkg_name
            """
        ).fetchall()
        for pkg, enabled, scopes in rows:
            packages[pkg] = {
                "enabled": "enabled" if enabled == 1 else ("disabled" if enabled == 0 else "standby"),
                "scopes": sorted(set(scopes.split(","))) if scopes else [],
            }
    elif "modules" in tables:
        rows = cur.execute("SELECT module_pkg_name, enabled FROM modules").fetchall()
        for pkg, enabled in rows:
            packages[pkg] = {
                "enabled": "enabled" if enabled else "disabled",
                "scopes": [],
            }
    con.close()
    mtime = dt.datetime.fromtimestamp(db_path.stat().st_mtime).strftime("%Y-%m-%d %H:%M")
    return {
        "source": str(db_path.relative_to(REPO_ROOT)) if db_path.is_relative_to(REPO_ROOT) else str(db_path),
        "captured_at": mtime,
        "packages": packages,
    }


def get_local_fork_head(local_fork: str | None) -> tuple[str | None, str | None]:
    if not local_fork:
        return None, None
    p = REPO_ROOT / local_fork
    if not (p / ".git").exists():
        return None, None
    try:
        sha = subprocess.check_output(["git", "-C", str(p), "rev-parse", "HEAD"], text=True, stderr=subprocess.DEVNULL).strip()
        br = subprocess.check_output(["git", "-C", str(p), "rev-parse", "--abbrev-ref", "HEAD"], text=True, stderr=subprocess.DEVNULL).strip()
        return sha, br
    except Exception:
        return None, None


def gh_headers(token: str) -> dict[str, str]:
    h = {"Accept": "application/vnd.github+json", "User-Agent": USER_AGENT}
    if token:
        h["Authorization"] = f"Bearer {token}"
    return h


def check_github_source(src: dict[str, Any], baseline: dict[str, Any], token: str, deep: bool = False) -> dict[str, Any]:
    repo = src["repo"]
    branch = src.get("branch")
    check_commits = src.get("check_commits", True)
    check_releases = src.get("check_releases", True)
    include_pre = src.get("include_prerelease", False)
    headers = gh_headers(token)

    eff_base_commit = src.get("baseline_commit", baseline.get("commit"))
    eff_base_ver = src.get("baseline_version", baseline.get("version"))
    eff_base_vc = src.get("baseline_version_code", baseline.get("version_code"))

    result: dict[str, Any] = {
        "type": "github",
        "repo": repo,
        "url": f"https://github.com/{repo}",
        "status": "UP_TO_DATE",
        "errors": [],
    }

    target_branch = branch
    if check_commits and not target_branch:
        _, repo_meta, err = http_json(f"https://api.github.com/repos/{repo}", headers)
        if err or not isinstance(repo_meta, dict):
            result["status"] = "ERROR"
            result["errors"].append(err or "invalid repo response")
            return result
        target_branch = repo_meta.get("default_branch", "main")
        result["pushed_at"] = (repo_meta.get("pushed_at") or "")[:10]
    if target_branch:
        result["branch"] = target_branch

    # 1) Check recent commits on target branch (single compact API call; avoids giant compare payloads during scan)
    if check_commits and target_branch:
        _, commits_list, err_c = http_json(
            f"https://api.github.com/repos/{repo}/commits?sha={urllib.parse.quote(target_branch, safe='')}&per_page=15",
            headers,
        )
        if err_c or not isinstance(commits_list, list) or not commits_list:
            result["status"] = "ERROR"
            result["errors"].append(f"commits {target_branch}: {err_c or 'empty'}")
        else:
            top = commits_list[0]
            remote_sha = top.get("sha", "")
            commit_date = (top.get("commit", {}).get("committer", {}).get("date") or "")[:10]
            commit_msg = (top.get("commit", {}).get("message") or "").splitlines()[0]
            result["remote_commit"] = remote_sha[:10]
            result["remote_commit_full"] = remote_sha
            result["remote_commit_date"] = commit_date
            result["remote_commit_msg"] = commit_msg

            if eff_base_commit:
                if remote_sha and not remote_sha.startswith(eff_base_commit[:7]):
                    newer = []
                    hit_base = False
                    for c in commits_list:
                        if c.get("sha", "").startswith(eff_base_commit[:7]):
                            hit_base = True
                            break
                        newer.append(
                            {
                                "sha": c["sha"][:8],
                                "date": (c.get("commit", {}).get("committer", {}).get("date") or "")[:10],
                                "message": (c.get("commit", {}).get("message") or "").splitlines()[0],
                            }
                        )
                    if newer:
                        result["status"] = "UPDATE_COMMITS"
                        result["ahead_by"] = len(newer) if hit_base else f"{len(newer)}+"
                        result["new_commits"] = newer
                    if deep:
                        _, cmp_data, c_err = http_json(
                            f"https://api.github.com/repos/{repo}/compare/{urllib.parse.quote(eff_base_commit)}...{urllib.parse.quote(target_branch)}",
                            headers,
                            timeout=25,
                        )
                        if not c_err and isinstance(cmp_data, dict):
                            result["ahead_by"] = cmp_data.get("ahead_by", result.get("ahead_by"))
                            files = cmp_data.get("files") or []
                            result["changed_files_count"] = len(files)
                            result["changed_files_sample"] = [
                                f"{f.get('filename')} (+{f.get('additions',0)}/-{f.get('deletions',0)})" for f in files[:30]
                            ]
            else:
                reviewed_at = baseline.get("reviewed_at") or ""
                if commit_date and reviewed_at and commit_date > reviewed_at:
                    newer = [
                        {
                            "sha": c["sha"][:8],
                            "date": (c.get("commit", {}).get("committer", {}).get("date") or "")[:10],
                            "message": (c.get("commit", {}).get("message") or "").splitlines()[0],
                        }
                        for c in commits_list
                        if (c.get("commit", {}).get("committer", {}).get("date") or "")[:10] > reviewed_at
                    ]
                    if newer:
                        result["status"] = "UPDATE_COMMITS"
                        result["ahead_by"] = len(newer)
                        result["new_commits"] = newer

    # 2) Check releases
    if check_releases:
        _, rels, err_r = http_json(f"https://api.github.com/repos/{repo}/releases?per_page=5", headers)
        if not err_r and isinstance(rels, list) and rels:
            stable = next((r for r in rels if not r.get("draft") and not r.get("prerelease")), None)
            pre = next((r for r in rels if not r.get("draft") and r.get("prerelease")), None)

            if stable:
                tag = stable.get("tag_name", "")
                pub = (stable.get("published_at") or "")[:10]
                t_vc, t_vn = parse_xposed_tag(tag)
                result["latest_release"] = tag
                result["latest_release_date"] = pub
                result["latest_release_url"] = stable.get("html_url", "")
                result["latest_release_notes"] = (stable.get("body") or "").strip()[:2500]
                if is_newer_version(t_vn if t_vc is not None else tag, eff_base_ver, t_vc, eff_base_vc if t_vc is not None else None):
                    result["status"] = "UPDATE_RELEASE"

            if include_pre and pre:
                ptag = pre.get("tag_name", "")
                ppub = (pre.get("published_at") or "")[:10]
                pt_vc, pt_vn = parse_xposed_tag(ptag)
                result["latest_prerelease"] = ptag
                result["latest_prerelease_date"] = ppub
                result["latest_prerelease_url"] = pre.get("html_url", "")
                result["latest_prerelease_notes"] = (pre.get("body") or "").strip()[:2500]
                if result["status"] != "UPDATE_RELEASE" and is_newer_prerelease(
                    pt_vn if pt_vc is not None else ptag, eff_base_ver, pt_vc, eff_base_vc if pt_vc is not None else None
                ):
                    if not stable or ppub >= (stable.get("published_at") or "")[:10]:
                        result["status"] = "UPDATE_PRERELEASE"

    return result


def check_xposed_repo_source(src: dict[str, Any], baseline: dict[str, Any], token: str) -> dict[str, Any]:
    pkg = src["pkg"]
    headers = gh_headers(token)
    result: dict[str, Any] = {
        "type": "xposed_repo",
        "pkg": pkg,
        "url": f"https://github.com/Xposed-Modules-Repo/{pkg}/releases",
        "status": "UP_TO_DATE",
        "errors": [],
    }
    code, rels, err = http_json(f"https://api.github.com/repos/Xposed-Modules-Repo/{pkg}/releases?per_page=5", headers)
    if err or not isinstance(rels, list):
        result["status"] = "ERROR"
        result["errors"].append(err or "invalid releases response")
        return result
    if not rels:
        return result

    stable = next((r for r in rels if not r.get("draft") and not r.get("prerelease")), None)
    pre = next((r for r in rels if not r.get("draft") and r.get("prerelease")), None)
    base_ver = baseline.get("version")
    base_vc = baseline.get("version_code")

    if stable:
        tag = stable.get("tag_name", "")
        pub = (stable.get("published_at") or "")[:10]
        r_vc, r_vn = parse_xposed_tag(tag)
        result["latest_release"] = tag
        result["latest_version_code"] = r_vc
        result["latest_version_name"] = r_vn
        result["latest_release_date"] = pub
        result["latest_release_url"] = stable.get("html_url", "")
        result["latest_release_notes"] = (stable.get("body") or "").strip()[:2500]
        result["assets"] = [
            {"name": a.get("name"), "size": a.get("size"), "url": a.get("browser_download_url")}
            for a in (stable.get("assets") or [])
        ]
        if is_newer_version(r_vn, base_ver, r_vc, base_vc):
            result["status"] = "UPDATE_RELEASE"

    if pre:
        ptag = pre.get("tag_name", "")
        ppub = (pre.get("published_at") or "")[:10]
        p_vc, p_vn = parse_xposed_tag(ptag)
        result["latest_prerelease"] = ptag
        result["latest_prerelease_date"] = ppub
        result["latest_prerelease_notes"] = (pre.get("body") or "").strip()[:2500]
        if result["status"] != "UPDATE_RELEASE" and is_newer_prerelease(p_vn, base_ver, p_vc, base_vc):
            if not stable or ppub >= (stable.get("published_at") or "")[:10]:
                result["status"] = "UPDATE_PRERELEASE"

    return result


def check_codefloe_source(src: dict[str, Any], baseline: dict[str, Any]) -> dict[str, Any]:
    repo = src["repo"]
    branch = src.get("branch", "main")
    headers = {"User-Agent": USER_AGENT}
    cf_token = os.environ.get("CODEFLOE_TOKEN", "").strip()
    if cf_token:
        headers["Authorization"] = f"token {cf_token}"

    result: dict[str, Any] = {
        "type": "codefloe",
        "repo": repo,
        "branch": branch,
        "url": f"https://codefloe.com/{repo}",
        "status": "UP_TO_DATE",
        "errors": [],
    }
    base_url = f"https://codefloe.com/api/v1/repos/{repo}"
    _, commits, err = http_json(f"{base_url}/commits?sha={urllib.parse.quote(branch)}&limit=12", headers)
    if err or not isinstance(commits, list) or not commits:
        result["status"] = "ERROR"
        result["errors"].append(err or "empty commits")
        return result

    top = commits[0]
    remote_sha = top.get("sha", "")
    commit_date = (top.get("commit", {}).get("committer", {}).get("date") or "")[:10]
    commit_msg = (top.get("commit", {}).get("message") or "").splitlines()[0]
    result["remote_commit"] = remote_sha[:10]
    result["remote_commit_full"] = remote_sha
    result["remote_commit_date"] = commit_date
    result["remote_commit_msg"] = commit_msg

    base_commit = baseline.get("commit")
    if base_commit:
        if not remote_sha.startswith(base_commit[:7]):
            newer = []
            for c in commits:
                if c.get("sha", "").startswith(base_commit[:7]):
                    break
                newer.append(
                    {
                        "sha": c["sha"][:8],
                        "date": (c.get("commit", {}).get("committer", {}).get("date") or "")[:10],
                        "message": (c.get("commit", {}).get("message") or "").splitlines()[0],
                    }
                )
            if newer:
                result["status"] = "UPDATE_COMMITS"
                result["ahead_by"] = len(newer)
                result["new_commits"] = newer
    else:
        reviewed_at = baseline.get("reviewed_at") or ""
        if commit_date and reviewed_at and commit_date > reviewed_at:
            result["status"] = "UPDATE_COMMITS"
            result["new_commits"] = [
                {
                    "sha": c["sha"][:8],
                    "date": (c.get("commit", {}).get("committer", {}).get("date") or "")[:10],
                    "message": (c.get("commit", {}).get("message") or "").splitlines()[0],
                }
                for c in commits
                if (c.get("commit", {}).get("committer", {}).get("date") or "")[:10] >= reviewed_at
            ]

    # Also check Codefloe releases
    _, rels, err_r = http_json(f"{base_url}/releases?limit=3", headers)
    if not err_r and isinstance(rels, list) and rels:
        stable = next((r for r in rels if not r.get("draft") and not r.get("prerelease")), None)
        if stable:
            tag = stable.get("tag_name", "")
            pub = (stable.get("published_at") or "")[:10]
            result["latest_release"] = tag
            result["latest_release_date"] = pub
            result["latest_release_notes"] = (stable.get("body") or "").strip()[:2500]
            if is_newer_version(tag, baseline.get("version")):
                result["status"] = "UPDATE_RELEASE"

    return result


def check_entry(entry: dict[str, Any], token: str, device_pkgs: dict[str, Any], deep: bool = False) -> dict[str, Any]:
    baseline = dict(entry.get("baseline") or {})
    pkg = entry.get("package")
    alt_pkgs = entry.get("alt_packages") or []

    # Enrich device state
    dev_info = None
    matched_pkg = None
    for candidate in ([pkg] if pkg else []) + list(alt_pkgs):
        if candidate and candidate in device_pkgs:
            dev_info = device_pkgs[candidate]
            matched_pkg = candidate
            break

    # If local_fork exists and baseline has no commit, try reading local fork HEAD
    fork_sha, fork_br = get_local_fork_head(entry.get("local_fork"))

    source_results = []
    for src in entry.get("sources") or []:
        stype = src.get("type")
        if stype == "github":
            source_results.append(check_github_source(src, baseline, token, deep=deep))
        elif stype == "xposed_repo":
            source_results.append(check_xposed_repo_source(src, baseline, token))
        elif stype == "codefloe":
            source_results.append(check_codefloe_source(src, baseline))
        elif stype == "manual":
            source_results.append(
                {
                    "type": "manual",
                    "url": src.get("url", ""),
                    "hint": src.get("hint", ""),
                    "status": "MANUAL",
                    "errors": [],
                }
            )

    # Aggregate status across sources (highest urgency wins; MANUAL doesn't override real updates,
    # and UP_TO_DATE on xposed_repo doesn't override MANUAL when primary source is manual like FunBox)
    statuses = [s["status"] for s in source_results]
    if "UPDATE_RELEASE" in statuses:
        agg = "UPDATE_RELEASE"
    elif "UPDATE_PRERELEASE" in statuses:
        agg = "UPDATE_PRERELEASE"
    elif "UPDATE_COMMITS" in statuses:
        agg = "UPDATE_COMMITS"
    elif "MANUAL" in statuses:
        agg = "MANUAL"
    elif "ERROR" in statuses:
        agg = "ERROR"
    else:
        agg = "UP_TO_DATE"

    # Build concise summary string of remote state
    remote_parts = []
    for s in source_results:
        if s["type"] == "xposed_repo" and s.get("latest_release"):
            remote_parts.append(f"XRepo:{s['latest_release']}({s.get('latest_release_date','')})")
        elif s["type"] in ("github", "codefloe"):
            p = []
            if s.get("latest_release"):
                p.append(f"rel:{s['latest_release']}({s.get('latest_release_date','')})")
            if s.get("latest_prerelease") and s["status"] == "UPDATE_PRERELEASE":
                p.append(f"pre:{s['latest_prerelease']}({s.get('latest_prerelease_date','')})")
            if s.get("remote_commit"):
                ahead = f"+{s['ahead_by']}" if s.get("ahead_by") else ""
                p.append(f"{s.get('branch','')}@{s['remote_commit']}{ahead}({s.get('remote_commit_date','')})")
            if p:
                remote_parts.append(" ".join(p))
        elif s["type"] == "manual":
            remote_parts.append(s.get("hint") or s.get("url") or "manual")

    return {
        "id": entry["id"],
        "name": entry["name"],
        "category": entry["category"],
        "target_module": entry.get("target_module"),
        "package": pkg,
        "matched_device_package": matched_pkg,
        "device_state": dev_info,
        "fusion_role": entry.get("fusion_role"),
        "local_fork": entry.get("local_fork"),
        "local_fork_head": f"{fork_br}@{fork_sha[:10]}" if fork_sha else None,
        "baseline": baseline,
        "status": agg,
        "remote_summary": " | ".join(remote_parts) if remote_parts else "-",
        "sources": source_results,
    }


def render_markdown_report(report: dict[str, Any], only_changed: bool = False) -> str:
    lines: list[str] = []
    lines.append(f"# ganvivo 上游雷达巡检报告 ({report['generated_at']})")
    lines.append("")
    dev = report.get("device_meta") or {}
    lines.append(
        f"- **设备状态来源**: `{dev.get('source', 'none')}`（采集时间：`{dev.get('captured_at') or 'N/A'}`）"
    )
    counts = report["counts"]
    lines.append(
        f"- **巡检汇总**: 共 `{counts['total']}` 项 ｜ "
        f"🔴 新发行版 `{counts['UPDATE_RELEASE']}` ｜ "
        f"🟠 新预览版 `{counts['UPDATE_PRERELEASE']}` ｜ "
        f"🟡 有新提交 `{counts['UPDATE_COMMITS']}` ｜ "
        f"🟢 已对齐 `{counts['UP_TO_DATE']}` ｜ "
        f"⚪ 手动渠道 `{counts['MANUAL']}` ｜ "
        f"⚠️ 异常 `{counts['ERROR']}`"
    )
    lines.append("")

    untracked = report.get("untracked_on_device") or []
    if untracked:
        lines.append("## ⚠️ 设备侧未纳入雷达的新模块")
        lines.append("")
        for item in untracked:
            lines.append(f"- `{item['package']}` (`{item['enabled']}`, scopes: `{','.join(item['scopes']) or '-'}`)")
        lines.append("")

    for cat_key, cat_title in CATEGORY_LABELS.items():
        items = [r for r in report["results"] if r["category"] == cat_key]
        if only_changed:
            items = [r for r in items if r["status"] in ("UPDATE_RELEASE", "UPDATE_PRERELEASE", "UPDATE_COMMITS", "ERROR")]
        if not items:
            continue
        items.sort(key=lambda x: (STATUS_ORDER.get(x["status"], 9), x["id"]))
        lines.append(f"## {cat_title}")
        lines.append("")
        lines.append("| 状态 | ID | 名称 | 设备状态 | 目标战线 | 基线 | 上游最新 |")
        lines.append("|---|---|---|---|---|---|---|")
        for r in items:
            badge = STATUS_BADGE.get(r["status"], r["status"])
            dev_s = r["device_state"]["enabled"] if r.get("device_state") else "-"
            if r.get("device_state") and r["device_state"].get("version_name"):
                dev_s += f" ({r['device_state']['version_name']})"
            base = r["baseline"]
            base_str = " / ".join(
                x
                for x in [
                    base.get("version"),
                    f"@{base['commit'][:8]}" if base.get("commit") else None,
                ]
                if x
            ) or "-"
            target = f"`{r['target_module']}`" if r.get("target_module") else "-"
            lines.append(
                f"| {badge} | `{r['id']}` | {r['name']} | {dev_s} | {target} | `{base_str}` | {r['remote_summary']} |"
            )
        lines.append("")

    # Detailed digest for changed entries
    changed = [
        r
        for r in report["results"]
        if r["status"] in ("UPDATE_RELEASE", "UPDATE_PRERELEASE", "UPDATE_COMMITS")
    ]
    changed.sort(key=lambda x: (STATUS_ORDER.get(x["status"], 9), x["category"], x["id"]))
    if changed:
        lines.append("## 🔍 变更详情摘要（供代码融合与升级研判）")
        lines.append("")
        for r in changed:
            badge = STATUS_BADGE.get(r["status"], r["status"])
            lines.append(f"### {badge} `{r['id']}` — {r['name']}")
            lines.append(
                f"- **归类**: `{r['category']}` ｜ **融合角色**: `{r.get('fusion_role')}` ｜ "
                f"**目标模块**: `{r.get('target_module') or '原生直装'}`"
            )
            if r["baseline"].get("notes"):
                lines.append(f"- **本地备注**: {r['baseline']['notes']}")
            for s in r["sources"]:
                if s["status"] not in ("UPDATE_RELEASE", "UPDATE_PRERELEASE", "UPDATE_COMMITS"):
                    continue
                lines.append(f"- **上游源**: `{s.get('repo') or s.get('pkg')}` ({s.get('url','')})")
                if s.get("latest_release") and s["status"] == "UPDATE_RELEASE":
                    lines.append(f"  - 新发行版: **`{s['latest_release']}`** ({s.get('latest_release_date','')})")
                    notes = (s.get("latest_release_notes") or "").strip()
                    if notes:
                        snippet = "\n".join("    > " + ln for ln in notes.splitlines()[:18])
                        lines.append(snippet)
                if s.get("latest_prerelease") and s["status"] == "UPDATE_PRERELEASE":
                    lines.append(f"  - 新预览版: **`{s['latest_prerelease']}`** ({s.get('latest_prerelease_date','')})")
                    notes = (s.get("latest_prerelease_notes") or "").strip()
                    if notes:
                        snippet = "\n".join("    > " + ln for ln in notes.splitlines()[:15])
                        lines.append(snippet)
                if s.get("new_commits"):
                    cnt = s.get("ahead_by") or len(s["new_commits"])
                    lines.append(f"  - 新增提交（共 {cnt} 条，展示最新 {len(s['new_commits'])} 条）:")
                    for c in s["new_commits"]:
                        lines.append(f"    - `{c['sha']}` ({c['date']}) {c['message']}")
                if s.get("changed_files_sample"):
                    lines.append(
                        f"  - 变更文件（共 {s.get('changed_files_count')} 个）: "
                        + ", ".join(f"`{f}`" for f in s["changed_files_sample"][:10])
                    )
            lines.append("")

    return "\n".join(lines) + "\n"


def filter_entries(entries: list[dict[str, Any]], args: argparse.Namespace, device_pkgs: dict[str, Any]) -> list[dict[str, Any]]:
    out = list(entries)
    if getattr(args, "category", None):
        cats = set(args.category)
        out = [e for e in out if e["category"] in cats]
    if getattr(args, "id", None):
        ids = set(args.id)
        out = [e for e in out if e["id"] in ids]
    if getattr(args, "target", None):
        targets = [t.lower() for t in args.target]
        out = [
            e
            for e in out
            if e.get("target_module")
            and any(t == e["target_module"].lower() or t in e["target_module"].lower() for t in targets)
        ]
    if getattr(args, "scope", None):
        scopes = [s.lower() for s in args.scope]
        out = [
            e
            for e in out
            if any(
                any(s == sc.lower() or s in sc.lower() for s in scopes)
                for sc in (e.get("scope") or [])
            )
        ]
    if getattr(args, "enabled_only", False):
        out = [
            e
            for e in out
            if (e.get("package") in device_pkgs and device_pkgs[e["package"]].get("enabled") == "enabled")
            or any(p in device_pkgs and device_pkgs[p].get("enabled") == "enabled" for p in (e.get("alt_packages") or []))
            or e["category"] == "upstream-derived"
        ]
    return out


def cmd_scan(args: argparse.Namespace) -> int:
    reg = load_registry(Path(args.registry))
    token = get_github_token()
    device_state = load_device_state()
    device_pkgs = device_state.get("packages") or {}

    entries = filter_entries(reg["entries"], args, device_pkgs)

    if not entries:
        print("没有匹配到任何注册表条目。", file=sys.stderr)
        return 1

    t0 = time.time()
    max_workers = max(1, min(args.workers, len(entries)))
    with concurrent.futures.ThreadPoolExecutor(max_workers=max_workers) as ex:
        results = list(ex.map(lambda e: check_entry(e, token, device_pkgs, deep=False), entries))
    elapsed = round(time.time() - t0, 1)
    print(f"[scan] {len(results)} entries checked in {elapsed}s (auth={'gh' if token else 'anon'}, http={'requests' if _requests else 'urllib'})", file=sys.stderr)

    # Detect untracked packages installed on device
    known_pkgs = set(reg.get("owned_packages") or [])
    for e in reg["entries"]:
        if e.get("package"):
            known_pkgs.add(e["package"])
        for ap in e.get("alt_packages") or []:
            known_pkgs.add(ap)
    untracked = [
        {"package": pkg, "enabled": info.get("enabled"), "scopes": info.get("scopes", [])}
        for pkg, info in sorted(device_pkgs.items())
        if pkg not in known_pkgs
    ]

    counts = {k: 0 for k in STATUS_ORDER}
    counts["total"] = len(results)
    for r in results:
        counts[r["status"]] = counts.get(r["status"], 0) + 1

    report = {
        "generated_at": dt.datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "github_authenticated": bool(token),
        "device_meta": {
            "source": device_state.get("source"),
            "captured_at": device_state.get("captured_at"),
        },
        "counts": counts,
        "untracked_on_device": untracked,
        "results": results,
    }

    md = render_markdown_report(report, only_changed=args.only_changed)

    if not args.no_save:
        CACHE_ROOT.mkdir(parents=True, exist_ok=True)
        (CACHE_ROOT / "latest-report.json").write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        (CACHE_ROOT / "latest-report.md").write_text(md, encoding="utf-8")

    if args.format == "json":
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        print(md)
        if not args.no_save:
            print(f"[saved] {CACHE_ROOT / 'latest-report.md'} & latest-report.json", file=sys.stderr)
    return 0


def cmd_inspect(args: argparse.Namespace) -> int:
    reg = load_registry(Path(args.registry))
    by_id = {e["id"]: e for e in reg["entries"]}
    token = get_github_token()
    device_pkgs = (load_device_state().get("packages") or {})
    diffs_dir = CACHE_ROOT / "diffs"

    target_ids: list[str] = list(args.ids or [])
    if getattr(args, "target", None) or getattr(args, "scope", None):
        matched = filter_entries(reg["entries"], args, device_pkgs)
        for e in matched:
            if e["id"] not in target_ids:
                target_ids.append(e["id"])
    if not target_ids:
        print("请提供条目 id，或使用 --target / --scope 按战线/宿主包名批量审查。", file=sys.stderr)
        return 1

    for eid in target_ids:
        entry = by_id.get(eid)
        if not entry:
            print(f"[ERR] 未找到 id={eid}", file=sys.stderr)
            continue
        res = check_entry(entry, token, device_pkgs, deep=True)
        print("=" * 72)
        print(f"{STATUS_BADGE.get(res['status'], res['status'])} {res['id']} — {res['name']}")
        print(f"category={res['category']} role={res['fusion_role']} target={res['target_module']}")
        print(f"baseline={json.dumps(res['baseline'], ensure_ascii=False)}")
        for s in res["sources"]:
            print(f"\n--- Source [{s['type']}]: {s.get('repo') or s.get('pkg') or s.get('url')} ({s['status']}) ---")
            if s.get("errors"):
                print("  errors:", s["errors"])
            if s.get("latest_release"):
                print(f"  latest_release: {s['latest_release']} ({s.get('latest_release_date','')}) {s.get('latest_release_url','')}")
                if s.get("latest_release_notes"):
                    print("  release_notes:")
                    for ln in s["latest_release_notes"].splitlines():
                        print("    " + ln)
            if s.get("latest_prerelease"):
                print(f"  latest_prerelease: {s['latest_prerelease']} ({s.get('latest_prerelease_date','')})")
                if s.get("latest_prerelease_notes"):
                    print("  prerelease_notes:")
                    for ln in s["latest_prerelease_notes"].splitlines()[:30]:
                        print("    " + ln)
            if s.get("new_commits"):
                print(f"  commits ({s.get('ahead_by') or len(s['new_commits'])}):")
                for c in s["new_commits"]:
                    print(f"    {c['sha']} ({c['date']}) {c['message']}")
            if s.get("changed_files_sample"):
                print(f"  changed_files ({s.get('changed_files_count')}):")
                for fn in s["changed_files_sample"]:
                    print(f"    - {fn}")

            if args.fetch_diff and s["type"] == "github":
                base_c = res["baseline"].get("commit")
                target_br = s.get("branch", "main")
                ahead = s.get("ahead_by")
                has_ahead = (isinstance(ahead, int) and ahead > 0) or (isinstance(ahead, str) and bool(ahead))
                if base_c and has_ahead:
                    diffs_dir.mkdir(parents=True, exist_ok=True)
                    h = gh_headers(token)
                    h["Accept"] = "application/vnd.github.v3.diff"
                    st, diff_txt, derr = http_text(
                        f"https://api.github.com/repos/{s['repo']}/compare/{urllib.parse.quote(base_c)}...{urllib.parse.quote(target_br)}",
                        h,
                        timeout=45,
                    )
                    if not derr and diff_txt:
                        outp = diffs_dir / f"{eid}.patch"
                        outp.write_text(diff_txt, encoding="utf-8")
                        print(f"  [saved diff] {outp} ({len(diff_txt)} chars)")
                    else:
                        print(f"  [diff failed] {derr}")
    return 0


def cmd_sync_forks(args: argparse.Namespace) -> int:
    if not FORKS_ROOT.exists():
        print(f"forks 目录不存在: {FORKS_ROOT}", file=sys.stderr)
        return 1
    for d in sorted(FORKS_ROOT.iterdir()):
        if not d.is_dir() or not (d / ".git").exists():
            continue
        name = d.name
        dirty = subprocess.run(["git", "-C", str(d), "status", "--porcelain"], capture_output=True, text=True).stdout.strip()
        br = subprocess.run(["git", "-C", str(d), "rev-parse", "--abbrev-ref", "HEAD"], capture_output=True, text=True).stdout.strip()
        if dirty:
            print(f"[SKIP dirty] {name} ({br})")
            continue
        if br.startswith("local/"):
            print(f"[SKIP local branch] {name} ({br})")
            continue
        if args.dry_run:
            print(f"[DRY-RUN] would fetch & ff-only {name} ({br})")
            continue
        old_sha = subprocess.run(["git", "-C", str(d), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
        f_res = subprocess.run(["git", "-C", str(d), "fetch", "--quiet", "origin"], capture_output=True, text=True)
        if f_res.returncode != 0:
            print(f"[ERR fetch] {name}: {f_res.stderr.strip()}")
            continue
        m_res = subprocess.run(["git", "-C", str(d), "merge", "--ff-only", f"origin/{br}"], capture_output=True, text=True)
        new_sha = subprocess.run(["git", "-C", str(d), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
        if m_res.returncode != 0:
            print(f"[SKIP non-ff] {name} ({br}): {m_res.stderr.strip()}")
        elif old_sha != new_sha:
            log = subprocess.run(
                ["git", "-C", str(d), "log", "--oneline", f"{old_sha}..{new_sha}"],
                capture_output=True,
                text=True,
            ).stdout.strip()
            print(f"[UPDATED] {name} ({br}) {old_sha[:8]} -> {new_sha[:8]}\n{log}")
        else:
            print(f"[OK] {name} ({br}) @ {new_sha[:8]}")
    return 0


def cmd_snapshot_device(args: argparse.Namespace) -> int:
    """Strictly read-only device LSPosed module & version capture. Zero writes on device."""
    CACHE_ROOT.mkdir(parents=True, exist_ok=True)
    db_out = CACHE_ROOT / "device_lspd.db"
    serial_args = ["-s", args.serial] if args.serial else []

    def run_adb_bytes(adb_args: list[str]) -> bytes:
        if args.ssh:
            quoted = " ".join(subprocess.list2cmdline([a]) for a in ["adb", *serial_args, *adb_args])
            cmd = ["ssh", "-o", "ConnectTimeout=6", args.ssh, quoted]
        else:
            cmd = ["adb", *serial_args, *adb_args]
        env = os.environ.copy()
        env["MSYS_NO_PATHCONV"] = "1"
        env["MSYS2_ARG_CONV_EXCL"] = "/data;/system;/vendor;/proc;/sys;/sdcard"
        res = subprocess.run(cmd, capture_output=True, env=env, timeout=25)
        if res.returncode != 0:
            raise RuntimeError(res.stderr.decode("utf-8", errors="replace").strip() or f"exit {res.returncode}")
        return res.stdout

    # 1. Verify device online
    devs = run_adb_bytes(["devices"]).decode("utf-8", errors="replace")
    online = [ln.split()[0] for ln in devs.splitlines()[1:] if len(ln.split()) >= 2 and ln.split()[1] == "device"]
    if not online:
        print("未检测到在线 ADB 设备（严格只读，未做任何写入）。", file=sys.stderr)
        return 1

    # 2. Pipe modules_config.db directly to local cache (no temp file on device!)
    db_bytes = run_adb_bytes(["exec-out", "su -c 'cat /data/adb/lspd/config/modules_config.db'"])
    if not db_bytes.startswith(b"SQLite format 3"):
        print("拉取 modules_config.db 失败或非有效 SQLite 文件。", file=sys.stderr)
        return 1
    db_out.write_bytes(db_bytes)
    state = parse_lspd_db(db_out)

    # 3. Query installed versionCode / versionName for each module package (read-only dumpsys)
    pkgs = sorted(state["packages"].keys())
    if pkgs:
        sh_script = "; ".join(
            f"v=$(dumpsys package {p} 2>/dev/null | grep -m2 -E 'versionCode=|versionName=' | tr '\\n' ' '); echo \"{p}|$v\""
            for p in pkgs
        )
        out_txt = run_adb_bytes(["shell", sh_script]).decode("utf-8", errors="replace")
        for line in out_txt.splitlines():
            if "|" not in line:
                continue
            pkg, rest = line.split("|", 1)
            if pkg in state["packages"]:
                m_vc = re.search(r"versionCode=(\d+)", rest)
                m_vn = re.search(r"versionName=([^\s]+)", rest)
                if m_vc:
                    state["packages"][pkg]["version_code"] = int(m_vc.group(1))
                if m_vn:
                    state["packages"][pkg]["version_name"] = m_vn.group(1)

    state["source"] = f"adb-ro ({args.ssh or 'local'} / {online[0]})"
    state["captured_at"] = dt.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    out_json = CACHE_ROOT / "device_state.json"
    out_json.write_text(json.dumps(state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"[OK] 已只读采集 {len(pkgs)} 个模块状态 -> {out_json}")
    return 0


def cmd_mark_reviewed(args: argparse.Namespace) -> int:
    reg_path = Path(args.registry)
    reg = load_registry(reg_path)
    target = next((e for e in reg["entries"] if e["id"] == args.id), None)
    if not target:
        print(f"未找到 id={args.id}", file=sys.stderr)
        return 1
    base = target.setdefault("baseline", {})
    if args.version is not None:
        base["version"] = args.version
    if args.version_code is not None:
        base["version_code"] = args.version_code
    if args.commit is not None:
        base["commit"] = args.commit
    if args.local_version is not None:
        base["local_version"] = args.local_version
    if args.note is not None:
        base["notes"] = args.note
    base["reviewed_at"] = dt.date.today().isoformat()
    save_registry(reg_path, reg)
    print(f"[UPDATED] {args.id} baseline -> {json.dumps(base, ensure_ascii=False)}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="ganvivo 上游雷达：全量模块上游巡检与融合分析工具")
    p.add_argument("--registry", default=str(DEFAULT_REGISTRY), help="注册表 JSON 路径")
    sub = p.add_subparsers(dest="cmd")

    sp_scan = sub.add_parser("scan", help="并发扫描所有上游版本与提交")
    sp_scan.add_argument("--category", action="append", choices=list(CATEGORY_LABELS.keys()), help="按分类过滤（可多次传入）")
    sp_scan.add_argument("--id", action="append", help="按条目 id 过滤（可多次传入）")
    sp_scan.add_argument("--target", action="append", help="按目标战线过滤（子串匹配，如 nuke / xhook / liquidtab / vivo-workbench）")
    sp_scan.add_argument("--scope", action="append", help="按宿主包名过滤（子串匹配，如 com.ss.android.ugc.aweme / com.twitter.android）")
    sp_scan.add_argument("--only-changed", action="store_true", help="Markdown 表格仅展示有更新/异常条目")
    sp_scan.add_argument("--enabled-only", action="store_true", help="仅扫设备已启用模块与全部上游二改模块")
    sp_scan.add_argument("--format", choices=["md", "json"], default="md", help="输出格式")
    sp_scan.add_argument("--workers", type=int, default=16, help="并发线程数（默认 16）")
    sp_scan.add_argument("--no-save", action="store_true", help="不写入 cache/upstream-radar/latest-report.*")

    sp_insp = sub.add_parser("inspect", help="深度查看指定条目的 Release Notes / 提交 / 变更文件")
    sp_insp.add_argument("ids", nargs="*", help="条目 id 列表（与 --target / --scope 至少给其一）")
    sp_insp.add_argument("--target", action="append", help="按目标战线批量展开审查（如 --target nuke 会展开全部抖音生态）")
    sp_insp.add_argument("--scope", action="append", help="按宿主包名批量展开审查（如 --scope com.ss.android.ugc.aweme）")
    sp_insp.add_argument("--fetch-diff", action="store_true", help="将 GitHub compare diff 保存到 cache/upstream-radar/diffs/<id>.patch")

    sp_sync = sub.add_parser("sync-forks", help="快进更新 forks/ 下干净的只读参考仓")
    sp_sync.add_argument("--dry-run", action="store_true", help="只预览不执行")

    sp_dev = sub.add_parser("snapshot-device", help="只读采集设备当前 LSPosed 模块列表与版本号（零设备落盘）")
    sp_dev.add_argument("--ssh", default=None, help="通过远程主机执行 ADB（如 jige）")
    sp_dev.add_argument("--serial", default=None, help="指定 ADB 设备序列号")

    sp_mark = sub.add_parser("mark-reviewed", help="更新注册表中某条目的已核验基线")
    sp_mark.add_argument("id", help="条目 id")
    sp_mark.add_argument("--version", default=None)
    sp_mark.add_argument("--version-code", type=int, default=None)
    sp_mark.add_argument("--commit", default=None)
    sp_mark.add_argument("--local-version", default=None)
    sp_mark.add_argument("--note", default=None)

    return p


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    cmd = args.cmd or "scan"
    if cmd == "scan":
        if not hasattr(args, "category"):
            args = parser.parse_args(["scan"])
        return cmd_scan(args)
    if cmd == "inspect":
        return cmd_inspect(args)
    if cmd == "sync-forks":
        return cmd_sync_forks(args)
    if cmd == "snapshot-device":
        return cmd_snapshot_device(args)
    if cmd == "mark-reviewed":
        return cmd_mark_reviewed(args)
    parser.print_help()
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
