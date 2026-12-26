#!/usr/bin/env python3
"""
Nexo4K Release & Provenance CLI (pure Python 3 stdlib).

Handles:
- Release readiness & duplicate-tag checks per channel (Stable vs Beta).
- Channel-isolated release notes extraction for GitHub Releases.
- Full execution provenance manifest generation (linking Workflow Version,
  Source Commit SHA, App Version, external Action SHA pins, job results,
  and artifact SHA-256 checksums).
- Release signing secrets sanity check (never prints secret values).
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

USES_RE = re.compile(r"uses:\s*([^\s#]+)")


def run_git(repo: Path, *args: str) -> tuple[int, str]:
    proc = subprocess.run(
        ["git", *args],
        cwd=str(repo),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    return proc.returncode, (proc.stdout or proc.stderr).strip()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def collect_action_pins(repo: Path) -> list[dict[str, str]]:
    pins: set[tuple[str, str]] = set()
    for sub in (".github/workflows", ".github/actions"):
        base = repo / sub
        if not base.exists():
            continue
        for f in sorted(base.rglob("*")):
            if not f.is_file() or f.suffix not in (".yml", ".yaml"):
                continue
            text = f.read_text(encoding="utf-8")
            for m in USES_RE.finditer(text):
                ref = m.group(1).strip().strip("'\"")
                if ref.startswith("./"):
                    continue
                if "@" in ref:
                    action, sha = ref.rsplit("@", 1)
                    pins.add((action, sha))
    return [{"action": a, "ref": s} for a, s in sorted(pins)]


def cmd_verify_secrets(args: argparse.Namespace) -> int:
    expected_alias = args.expected_alias
    required = [
        "RELEASE_KEYSTORE_BASE64",
        "RELEASE_STORE_PASSWORD",
        "RELEASE_KEY_PASSWORD",
        "RELEASE_KEY_ALIAS",
    ]
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        print(f"ERROR: Missing required GitHub signing secrets: {', '.join(missing)}", file=sys.stderr)
        return 1
    actual_alias = os.environ.get("RELEASE_KEY_ALIAS", "")
    if actual_alias != expected_alias:
        print(
            f"ERROR: RELEASE_KEY_ALIAS does not match expected keyAlias '{expected_alias}' "
            "configured in app/build.gradle.kts.",
            file=sys.stderr,
        )
        return 1
    print(f"[release_tools] Signing secrets verified (count=4, expected alias matched).")
    return 0


def cmd_verify_readiness(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    version_data = json.loads((repo / "version.json").read_text(encoding="utf-8"))
    ch = args.channel
    ch_state = version_data["channels"][ch]
    if ch_state["latestVersionName"] is None or ch_state["latestVersionCode"] is None:
        print(f"ERROR: Channel '{ch}' has no release configured in version.json.", file=sys.stderr)
        return 1

    expected_name = ch_state["latestVersionName"]
    expected_code = ch_state["latestVersionCode"]
    expected_tag = f"v{expected_name}"
    if args.expected_tag and args.expected_tag != expected_tag:
        print(
            f"ERROR: Requested tag '{args.expected_tag}' does not match active {ch} tag '{expected_tag}' in version.json.",
            file=sys.stderr,
        )
        return 1

    if ch == "stable" and "-beta." in expected_name:
        print(f"ERROR: Stable channel cannot release beta version '{expected_name}'.", file=sys.stderr)
        return 1
    if ch == "beta" and "-beta." not in expected_name:
        print(f"ERROR: Beta channel requires '-beta.N' suffix (got '{expected_name}').", file=sys.stderr)
        return 1

    code, inside = run_git(repo, "rev-parse", "--is-inside-work-tree")
    if code == 0 and inside == "true":
        tc, tout = run_git(repo, "tag", "--list", expected_tag)
        if tc == 0 and tout.strip() == expected_tag:
            print(f"ERROR: Tag '{expected_tag}' already exists. Refusing duplicate release.", file=sys.stderr)
            return 1

    print(
        json.dumps(
            {
                "channel": ch,
                "versionName": expected_name,
                "versionCode": expected_code,
                "tag": expected_tag,
                "minSupportedVersionCode": ch_state["minSupportedVersionCode"],
                "prerelease": ch == "beta",
                "makeLatest": ch == "stable",
            },
            indent=2,
        )
    )
    return 0


BASE_VERSION_RE = re.compile(r"^([0-9]+)\.([0-9])\.([0-9])(?:-beta\.([1-9][0-9]*))?$")


def compute_next_version(current_version: str, bump_kind: str) -> str:
    """
    Computes the next Nexo4K version using strict single-digit (0..9) minor/patch rules:
      - patch (sửa lỗi nhỏ 1.0.x): increments Z; if Z > 9, sets Z=0 and increments Y; if Y > 9, sets Y=0 and increments X.
      - major (nâng phiên bản lớn 1.x.0): increments Y and resets Z=0; if Y > 9, sets Y=0 and increments X (e.g. 1.9.0 -> 2.0.0).
    """
    m = BASE_VERSION_RE.match(current_version.strip())
    if not m:
        raise ValueError(
            f"Invalid version '{current_version}'. Expected X.Y.Z with Y and Z in 0..9."
        )
    x, y, z = int(m.group(1)), int(m.group(2)), int(m.group(3))
    if bump_kind == "patch":
        z += 1
        if z > 9:
            z = 0
            y += 1
            if y > 9:
                y = 0
                x += 1
    elif bump_kind == "major":
        y += 1
        z = 0
        if y > 9:
            y = 0
            x += 1
    else:
        raise ValueError(f"Unsupported bump kind '{bump_kind}'. Use 'patch' or 'major'.")
    return f"{x}.{y}.{z}"


def cmd_bump(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    version_path = repo / "version.json"
    data = json.loads(version_path.read_text(encoding="utf-8"))
    ch = args.channel
    releases = data.get("releases", [])
    max_code = max((int(r["versionCode"]) for r in releases), default=0)
    next_code = max_code + 1

    stable_latest = data["channels"]["stable"].get("latestVersionName") or "1.0.0"
    beta_latest = data["channels"]["beta"].get("latestVersionName")

    if ch == "stable":
        next_name = compute_next_version(stable_latest, args.kind)
    else:
        if args.kind == "beta" and beta_latest:
            m = BASE_VERSION_RE.match(beta_latest)
            if not m or not m.group(4):
                raise ValueError(f"Invalid beta version '{beta_latest}'")
            next_name = f"{m.group(1)}.{m.group(2)}.{m.group(3)}-beta.{int(m.group(4)) + 1}"
        else:
            kind = "patch" if args.kind == "beta" else args.kind
            base_target = compute_next_version(stable_latest, kind)
            next_name = f"{base_target}-beta.1"

    today = dt.date.today().isoformat()
    min_supported = int(data["channels"][ch].get("minSupportedVersionCode", 1))
    vi_notes = args.note_vi or [f"Cập nhật phiên bản {next_name}."]
    en_notes = args.note_en or [f"Release {next_name} update."]

    new_entry = {
        "versionName": next_name,
        "versionCode": next_code,
        "channel": ch,
        "tag": f"v{next_name}",
        "status": "draft",
        "commit": None,
        "releaseDate": today,
        "minSupportedVersionCode": min_supported,
        "updateRequired": False,
        "releaseNotes": {"vi": vi_notes, "en": en_notes},
    }

    if args.apply:
        code, inside = run_git(repo, "rev-parse", "--is-inside-work-tree")
        if code == 0 and inside == "true":
            for rel in releases:
                if rel.get("status") == "draft":
                    rtag = rel.get("tag")
                    if rtag:
                        rc, rsha = run_git(repo, "rev-list", "-n", "1", rtag)
                        if rc == 0 and rsha:
                            rel["status"] = "released"
                            if not rel.get("commit"):
                                rel["commit"] = rsha.splitlines()[0].strip()
        data["channels"][ch]["latestVersionName"] = next_name
        data["channels"][ch]["latestVersionCode"] = next_code
        data["channels"][ch]["status"] = "active"
        data["releases"].append(new_entry)
        version_path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    print(
        json.dumps(
            {
                "applied": bool(args.apply),
                "channel": ch,
                "kind": args.kind,
                "nextVersionName": next_name,
                "nextVersionCode": next_code,
                "nextTag": f"v{next_name}",
            },
            indent=2,
            ensure_ascii=False,
        )
    )
    return 0


def cmd_changelog_entry(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    version_data = json.loads((repo / "version.json").read_text(encoding="utf-8"))
    wf_data = json.loads((repo / ".github/workflow-registry.json").read_text(encoding="utf-8"))
    ch = args.channel
    ch_state = version_data["channels"][ch]
    target_name = args.version or ch_state["latestVersionName"]

    entry = next(
        (r for r in version_data["releases"] if r["channel"] == ch and r["versionName"] == target_name),
        None,
    )
    if entry is None:
        print(f"ERROR: No {ch} release found for version '{target_name}'.", file=sys.stderr)
        return 1

    code, head_sha = run_git(repo, "rev-parse", "HEAD")
    short_sha = head_sha[:8] if code == 0 else "unknown"
    body_lines = [
        f"# Nexo4K {entry['versionName']} (code {entry['versionCode']}) — {ch.upper()}",
        "",
        f"- **Kênh phát hành:** {ch.upper()}" + (" (Pre-release — không thay thế Stable Latest)" if ch == "beta" else " (Latest Release)"),
        f"- **Tag:** `{entry['tag']}`",
        f"- **Source commit:** `{short_sha}`",
        f"- **Workflow version:** `{wf_data.get('currentMilestoneTag', 'wf-v1.0.0')}`",
        f"- **Minimum supported versionCode:** `{entry['minSupportedVersionCode']}`",
        f"- **Ngày phát hành:** {entry['releaseDate']}",
        "",
        "## Thay đổi (Tiếng Việt)",
        *[f"- {line}" for line in entry["releaseNotes"]["vi"]],
        "",
        "## Changes (English)",
        *[f"- {line}" for line in entry["releaseNotes"]["en"]],
        "",
        "## Xác minh tệp (Checksums)",
        "Xem tệp `SHA256SUMS.txt` và `build-provenance.json` đính kèm cùng bản phát hành.",
        "",
    ]
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(body_lines), encoding="utf-8")
    print(f"[release_tools] Wrote channel-isolated release notes to {out_path}")
    return 0


def cmd_provenance(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    version_data = json.loads((repo / "version.json").read_text(encoding="utf-8"))
    wf_data = json.loads((repo / ".github/workflow-registry.json").read_text(encoding="utf-8"))

    code, head_sha = run_git(repo, "rev-parse", "HEAD")
    commit_sha = os.environ.get("GITHUB_SHA") or (head_sha if code == 0 else "unknown")

    artifacts: list[dict[str, Any]] = []
    for ap in args.artifact:
        p = Path(ap)
        if p.is_file():
            artifacts.append(
                {
                    "name": p.name,
                    "sizeBytes": p.stat().st_size,
                    "sha256": sha256_file(p),
                }
            )

    ch = args.channel
    ch_state = version_data["channels"].get(ch, {})
    manifest = {
        "schemaVersion": 1,
        "generatedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "identitySeparationNote": "workflowVersion tracks CI/CD automation (wf-v*), independent from app versionName/versionCode (v*).",
        "workflow": {
            "workflowFile": args.workflow_file or os.environ.get("GITHUB_WORKFLOW_REF", "local"),
            "workflowName": os.environ.get("GITHUB_WORKFLOW", "local"),
            "workflowVersion": wf_data.get("currentWorkflowVersion"),
            "workflowMilestoneTag": wf_data.get("currentMilestoneTag"),
            "runId": os.environ.get("GITHUB_RUN_ID", "local"),
            "runNumber": os.environ.get("GITHUB_RUN_NUMBER", "0"),
            "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT", "1"),
            "actor": os.environ.get("GITHUB_ACTOR", "local"),
        },
        "source": {
            "repository": os.environ.get("GITHUB_REPOSITORY", "local"),
            "commitSha": commit_sha,
            "gitRef": os.environ.get("GITHUB_REF", "local"),
            "gitRefName": os.environ.get("GITHUB_REF_NAME", "local"),
            "eventName": os.environ.get("GITHUB_EVENT_NAME", "local"),
        },
        "app": {
            "appId": version_data.get("appId"),
            "channel": ch,
            "versionName": ch_state.get("latestVersionName"),
            "versionCode": ch_state.get("latestVersionCode"),
            "minSupportedVersionCode": ch_state.get("minSupportedVersionCode"),
            "releaseTag": f"v{ch_state['latestVersionName']}" if ch_state.get("latestVersionName") else None,
        },
        "externalActions": collect_action_pins(repo),
        "jobResult": args.job_result,
        "artifacts": artifacts,
    }

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    # Optional GitHub Actions Step Summary output
    if args.write_summary:
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            lines = [
                "### Build & Release Provenance",
                "| Field | Value |",
                "|---|---|",
                f"| Workflow file | `{manifest['workflow']['workflowFile']}` |",
                f"| Workflow version | `{manifest['workflow']['workflowMilestoneTag']}` |",
                f"| Source commit | `{commit_sha}` |",
                f"| Git ref | `{manifest['source']['gitRef']}` |",
                f"| App channel | `{ch}` |",
                f"| App version | `{manifest['app']['versionName']}` (code `{manifest['app']['versionCode']}`) |",
                f"| Job result | `{args.job_result}` |",
                f"| Artifacts | `{len(artifacts)}` file(s) |",
                "",
            ]
            with Path(summary_path).open("a", encoding="utf-8") as sf:
                sf.write("\n".join(lines))

    print(f"[release_tools] Wrote provenance manifest to {out_path}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Nexo4K Release & Provenance CLI")
    p.add_argument("--repo", default=".")
    sub = p.add_subparsers(dest="cmd", required=True)

    vs = sub.add_parser("verify-secrets", help="Verify required signing secrets without printing values")
    vs.add_argument("--expected-alias", default="upload")
    vs.set_defaults(func=cmd_verify_secrets)

    vr = sub.add_parser("verify-readiness", help="Validate channel release readiness and duplicate tags")
    vr.add_argument("--channel", choices=["stable", "beta"], required=True)
    vr.add_argument("--expected-tag", default=None)
    vr.set_defaults(func=cmd_verify_readiness)

    ce = sub.add_parser("changelog-entry", help="Extract channel-isolated Markdown release notes")
    ce.add_argument("--channel", choices=["stable", "beta"], required=True)
    ce.add_argument("--version", default=None)
    ce.add_argument("--out", required=True)
    ce.set_defaults(func=cmd_changelog_entry)

    pr = sub.add_parser("provenance", help="Write build-provenance.json for execution traceability")
    pr.add_argument("--channel", choices=["stable", "beta"], default="stable")
    pr.add_argument("--workflow-file", default=None)
    pr.add_argument("--job-result", default="success")
    pr.add_argument("--artifact", action="append", default=[])
    pr.add_argument("--out", required=True)
    pr.add_argument("--write-summary", action="store_true")
    pr.set_defaults(func=cmd_provenance)

    bp = sub.add_parser("bump", help="Compute or apply next version using 0..9 rollover rules (patch 1.0.x, major 1.x.0)")
    bp.add_argument("--channel", choices=["stable", "beta"], default="stable")
    bp.add_argument("--kind", choices=["patch", "major", "beta"], required=True)
    bp.add_argument("--note-vi", action="append", default=[])
    bp.add_argument("--note-en", action="append", default=[])
    bp.add_argument("--apply", action="store_true")
    bp.set_defaults(func=cmd_bump)

    return p


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
