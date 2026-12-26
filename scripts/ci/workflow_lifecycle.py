#!/usr/bin/env python3
"""
Nexo4K GitHub Workflow Lifecycle Governance CLI (pure Python 3 stdlib).

Manages workflow validation, inspection at any Git commit/tag, diff & breaking-change
classification (patch/minor/major), milestone tag collision checks, and independent
workflow rollback without modifying app source code or moving Git tags.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

REGISTRY_REL = ".github/workflow-registry.json"
DEFAULT_TRACKED_PATHS = [
    ".github/workflows/",
    ".github/actions/",
    ".github/workflow-registry.json",
    "scripts/ci/",
    "version.schema.json",
]

SHA40_RE = re.compile(r"^[0-9a-f]{40}$")
WF_SEMVER_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+$")
SECRET_USE_RE = re.compile(r"secrets\.([A-Za-z_][A-Za-z0-9_]*)")
HARDCODED_SECRET_RE = re.compile(
    r"(?i)(store_?password|key_?password|keystore_?base64)\s*[:=]\s*['\"]?[A-Za-z0-9+/=]{12,}"
)

try:
    import yaml as _pyyaml  # type: ignore
except ImportError:
    _pyyaml = None


def run_git(repo: Path, *args: str) -> tuple[int, str]:
    proc = subprocess.run(
        ["git", *args],
        cwd=str(repo),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    out = (proc.stdout or "") + (proc.stderr if proc.returncode != 0 else "")
    return proc.returncode, out.strip()


def load_registry(repo: Path) -> dict[str, Any]:
    path = repo / REGISTRY_REL
    if not path.is_file():
        raise FileNotFoundError(f"Missing workflow registry: {path}")
    return json.loads(path.read_text(encoding="utf-8"))


# ---------------------------------------------------------------------------
# Lightweight structural YAML parser (used when PyYAML is not installed)
# ---------------------------------------------------------------------------
def _strip_inline_comment(line: str) -> str:
    in_s = False
    in_d = False
    for i, ch in enumerate(line):
        if ch == "'" and not in_d:
            in_s = not in_s
        elif ch == '"' and not in_s:
            in_d = not in_d
        elif ch == "#" and not in_s and not in_d:
            if i == 0 or line[i - 1].isspace():
                return line[:i].rstrip()
    return line.rstrip()


def _parse_scalar(val: str) -> Any:
    v = val.strip()
    if v in ("", "~", "null", "Null", "NULL"):
        return None
    if v in ("true", "True", "TRUE"):
        return True
    if v in ("false", "False", "FALSE"):
        return False
    if (v.startswith('"') and v.endswith('"')) or (v.startswith("'") and v.endswith("'")):
        return v[1:-1]
    if v.startswith("[") and v.endswith("]"):
        inner = v[1:-1].strip()
        if not inner:
            return []
        return [_parse_scalar(part) for part in inner.split(",")]
    if v.startswith("{") and v.endswith("}"):
        inner = v[1:-1].strip()
        if not inner:
            return {}
        res: dict[str, Any] = {}
        for part in inner.split(","):
            if ":" in part:
                k, rv = part.split(":", 1)
                res[k.strip().strip("'\"")] = _parse_scalar(rv)
        return res
    if re.fullmatch(r"-?\d+", v):
        return int(v)
    return v


def parse_yaml_structural(text: str, filename: str) -> tuple[dict[str, Any], list[str]]:
    """
    Validates basic YAML syntax (no tabs, balanced quotes, no duplicate sibling keys)
    and extracts the mapping tree needed for GitHub Actions governance checks.
    Uses PyYAML automatically when available.
    """
    errors: list[str] = []
    raw_lines = text.splitlines()

    # Tab & basic indentation checks always run
    for idx, line in enumerate(raw_lines, start=1):
        stripped_ws = line.lstrip(" ")
        if stripped_ws.startswith("\t"):
            errors.append(f"{filename}:{idx}: Tab indentation is forbidden in YAML.")
        if line.strip() and not line.strip().startswith("#"):
            # Unbalanced leading quote check for non-block scalars
            content = _strip_inline_comment(line).strip()
            if content.startswith("'") and content.count("'") == 1:
                errors.append(f"{filename}:{idx}: Possible unterminated single quote.")
            if content.startswith('"') and content.count('"') == 1:
                errors.append(f"{filename}:{idx}: Possible unterminated double quote.")

    if _pyyaml is not None:
        try:
            loaded = _pyyaml.safe_load(text)
            if not isinstance(loaded, dict):
                errors.append(f"{filename}: Root YAML document must be a mapping.")
                return {}, errors
            return loaded, errors
        except Exception as exc:
            errors.append(f"{filename}: YAML syntax error: {exc}")
            return {}, errors

    # Stdlib indentation-based mapping/list parser sufficient for GH Actions files
    root: dict[str, Any] = {}
    stack: list[tuple[int, Any]] = [(-1, root)]
    block_scalar_indent: int | None = None

    for idx, raw in enumerate(raw_lines, start=1):
        if block_scalar_indent is not None:
            if not raw.strip():
                continue
            cur_indent = len(raw) - len(raw.lstrip(" "))
            if cur_indent > block_scalar_indent:
                continue
            block_scalar_indent = None

        no_comment = _strip_inline_comment(raw)
        if not no_comment.strip():
            continue

        indent = len(no_comment) - len(no_comment.lstrip(" "))
        content = no_comment.strip()

        while len(stack) > 1 and indent <= stack[-1][0]:
            stack.pop()
        parent = stack[-1][1]

        if content.startswith("- "):
            item_body = content[2:].strip()
            if not isinstance(parent, list):
                # Convert empty dict placeholder into list if parent key expected a list
                errors.append(f"{filename}:{idx}: Unexpected sequence item under non-list parent.")
                continue
            if ":" in item_body and not (item_body.startswith('"') or item_body.startswith("'")):
                k, rv = item_body.split(":", 1)
                k = k.strip().strip("'\"")
                rv_s = rv.strip()
                item_obj: dict[str, Any] = {}
                if rv_s in ("|", ">", "|-", ">-", "|+", ">+"):
                    item_obj[k] = "<block>"
                    block_scalar_indent = indent
                    parent.append(item_obj)
                    stack.append((indent, item_obj))
                elif rv_s == "":
                    # Peek next non-empty line to see if list or dict
                    nxt_is_list = _next_is_list(raw_lines, idx, indent)
                    child: Any = [] if nxt_is_list else {}
                    item_obj[k] = child
                    parent.append(item_obj)
                    stack.append((indent, item_obj))
                    stack.append((indent + 1, child))
                else:
                    item_obj[k] = _parse_scalar(rv_s)
                    parent.append(item_obj)
                    stack.append((indent, item_obj))
            else:
                parent.append(_parse_scalar(item_body))
            continue

        if ":" not in content:
            errors.append(f"{filename}:{idx}: Expected 'key: value' mapping entry, got '{content}'.")
            continue

        k, rv = content.split(":", 1)
        key = k.strip().strip("'\"")
        val = rv.strip()

        if not isinstance(parent, dict):
            errors.append(f"{filename}:{idx}: Unexpected mapping key '{key}' inside sequence.")
            continue
        if key in parent:
            errors.append(f"{filename}:{idx}: Duplicate YAML key '{key}' in same mapping.")

        if val in ("|", ">", "|-", ">-", "|+", ">+"):
            parent[key] = "<block>"
            block_scalar_indent = indent
        elif val == "":
            nxt_is_list = _next_is_list(raw_lines, idx, indent)
            child = [] if nxt_is_list else {}
            parent[key] = child
            stack.append((indent, child))
        else:
            parent[key] = _parse_scalar(val)

    return root, errors


def _next_is_list(lines: list[str], current_idx_1based: int, cur_indent: int) -> bool:
    for line in lines[current_idx_1based:]:
        stripped = _strip_inline_comment(line)
        if not stripped.strip():
            continue
        ind = len(stripped) - len(stripped.lstrip(" "))
        if ind > cur_indent:
            return stripped.lstrip(" ").startswith("- ")
        return False
    return False


def _extract_uses_refs(doc: dict[str, Any]) -> list[str]:
    refs: list[str] = []

    def walk(node: Any) -> None:
        if isinstance(node, dict):
            u = node.get("uses")
            if isinstance(u, str):
                refs.append(u)
            for v in node.values():
                walk(v)
        elif isinstance(node, list):
            for item in node:
                walk(item)

    walk(doc)
    return refs


def _check_cycles(jobs: dict[str, Any], filename: str) -> list[str]:
    errors: list[str] = []
    deps: dict[str, list[str]] = {}
    for jid, jbody in jobs.items():
        if not isinstance(jbody, dict):
            continue
        needs = jbody.get("needs")
        if needs is None:
            deps[jid] = []
        elif isinstance(needs, str):
            deps[jid] = [needs]
        elif isinstance(needs, list):
            deps[jid] = [str(n) for n in needs]
        else:
            errors.append(f"{filename}: job '{jid}' has invalid 'needs' type.")
            deps[jid] = []

    for jid, nlist in deps.items():
        for dep in nlist:
            if dep not in jobs:
                errors.append(f"{filename}: job '{jid}' depends on missing job '{dep}'.")

    # DFS cycle detection
    state: dict[str, int] = {}  # 0=unvisited, 1=visiting, 2=done

    def dfs(u: str, path: list[str]) -> None:
        st = state.get(u, 0)
        if st == 1:
            errors.append(f"{filename}: cyclic job dependency detected: {' -> '.join(path + [u])}")
            return
        if st == 2:
            return
        state[u] = 1
        for nxt in deps.get(u, []):
            if nxt in jobs:
                dfs(nxt, path + [u])
        state[u] = 2

    for jid in jobs:
        dfs(jid, [])
    return errors


def _normalize_permissions(perm: Any) -> dict[str, str]:
    if isinstance(perm, str):
        return {"*": perm}
    if isinstance(perm, dict):
        return {str(k): str(v) for k, v in perm.items()}
    return {}


def _is_permission_elevated(old_p: dict[str, str], new_p: dict[str, str]) -> bool:
    rank = {"none": 0, "read": 1, "write": 2, "write-all": 3, "read-all": 1}
    if old_p == new_p:
        return False
    for k, nv in new_p.items():
        ov = old_p.get(k, old_p.get("*", "none"))
        if rank.get(nv, 2) > rank.get(ov, 0):
            return True
    return False


def _validate_single_workflow(
    rel_path: str,
    text: str,
    registry: dict[str, Any],
    is_action: bool,
) -> tuple[dict[str, Any], list[str], list[str]]:
    errors: list[str] = []
    warnings: list[str] = []
    doc, parse_errors = parse_yaml_structural(text, rel_path)
    errors.extend(parse_errors)

    allowed_secrets = set(registry.get("allowedSecrets", []))
    found_secrets = set(SECRET_USE_RE.findall(text))
    for sec in sorted(found_secrets):
        if sec not in allowed_secrets:
            errors.append(f"{rel_path}: references unapproved secret 'secrets.{sec}'.")

    if HARDCODED_SECRET_RE.search(text):
        errors.append(f"{rel_path}: possible hardcoded secret/password literal detected.")

    # Pinning check for external actions
    for ref in _extract_uses_refs(doc):
        if ref.startswith("./"):
            continue
        if "@" not in ref:
            errors.append(f"{rel_path}: action '{ref}' is missing a version/SHA pin.")
            continue
        _, pin = ref.rsplit("@", 1)
        if not SHA40_RE.match(pin):
            errors.append(
                f"{rel_path}: external action '{ref}' must be pinned to a full 40-char commit SHA (got '{pin}')."
            )

    if is_action:
        if "name" not in doc or "runs" not in doc:
            errors.append(f"{rel_path}: composite action must define 'name' and 'runs'.")
        return doc, errors, warnings

    # Workflow-specific checks
    if "on" not in doc and True not in doc:  # PyYAML parses bare `on:` as boolean True
        errors.append(f"{rel_path}: missing 'on:' trigger section.")

    top_perm = _normalize_permissions(doc.get("permissions"))
    if not top_perm:
        errors.append(f"{rel_path}: missing explicit top-level 'permissions:' (least privilege required).")
    if top_perm.get("*") == "write-all":
        errors.append(f"{rel_path}: 'permissions: write-all' is strictly forbidden.")

    jobs = doc.get("jobs")
    if not isinstance(jobs, dict) or not jobs:
        errors.append(f"{rel_path}: must define at least one job under 'jobs:'.")
        return doc, errors, warnings

    errors.extend(_check_cycles(jobs, rel_path))

    # Release workflow order & permission sanity
    wf_meta = registry.get("workflows", {}).get(rel_path, {})
    role = wf_meta.get("role", "")
    if role in ("release-stable", "release-beta"):
        conc = doc.get("concurrency")
        if not isinstance(conc, dict) or not conc.get("group"):
            errors.append(f"{rel_path}: release workflow must declare a 'concurrency.group' to prevent parallel release collisions.")
        if conc and conc.get("cancel-in-progress") is True:
            errors.append(f"{rel_path}: release workflow must set 'cancel-in-progress: false'.")
        # Ensure validation job runs before publish job
        if "publish" in jobs:
            pub_needs = jobs["publish"].get("needs")
            pub_needs_list = [pub_needs] if isinstance(pub_needs, str) else list(pub_needs or [])
            if "validate" not in pub_needs_list and "build" not in pub_needs_list:
                errors.append(f"{rel_path}: 'publish' job must depend on 'validate' and/or 'build'.")
        if "build" in jobs:
            b_needs = jobs["build"].get("needs")
            b_needs_list = [b_needs] if isinstance(b_needs, str) else list(b_needs or [])
            if "validate" not in b_needs_list:
                errors.append(f"{rel_path}: 'build' job must depend on 'validate' so releases never run on invalid versions.")
        if top_perm.get("contents") == "write":
            errors.append(
                f"{rel_path}: top-level permissions must stay 'contents: read'; grant 'contents: write' only on the 'publish' job."
            )

    # Check checkout fetch-depth for validation/release workflows
    if role in ("validation", "release-stable", "release-beta", "workflow-governance"):
        if "fetch-depth: 0" not in text:
            errors.append(f"{rel_path}: must use 'fetch-depth: 0' for full Git history validation.")

    return doc, errors, warnings


def _read_workflows_at_ref(repo: Path, ref: str) -> dict[str, str]:
    code, out = run_git(repo, "ls-tree", "-r", "--name-only", ref, "--", ".github/workflows", ".github/actions")
    if code != 0 or not out:
        return {}
    result: dict[str, str] = {}
    for path in out.splitlines():
        path = path.strip()
        if not path.endswith((".yml", ".yaml")):
            continue
        c2, content = run_git(repo, "show", f"{ref}:{path}")
        if c2 == 0:
            result[path] = content
    return result


def _read_workflows_disk(repo: Path) -> dict[str, str]:
    result: dict[str, str] = {}
    for sub in (".github/workflows", ".github/actions"):
        base = repo / sub
        if not base.exists():
            continue
        for p in sorted(base.rglob("*")):
            if p.is_file() and p.suffix in (".yml", ".yaml"):
                rel = p.relative_to(repo).as_posix()
                result[rel] = p.read_text(encoding="utf-8")
    return result


def classify_workflow_diff(
    old_files: dict[str, str],
    new_files: dict[str, str],
    registry: dict[str, Any],
) -> dict[str, Any]:
    changed_files: list[str] = []
    added_files: list[str] = []
    removed_files: list[str] = []
    breaking: list[str] = []
    minor: list[str] = []
    patch: list[str] = []
    impacted_jobs: list[str] = []

    all_paths = sorted(set(old_files) | set(new_files))
    for rel in all_paths:
        o_txt = old_files.get(rel)
        n_txt = new_files.get(rel)
        if o_txt is None and n_txt is not None:
            added_files.append(rel)
            minor.append(f"Added workflow/action: {rel}")
            continue
        if o_txt is not None and n_txt is None:
            removed_files.append(rel)
            breaking.append(f"Removed workflow/action: {rel}")
            continue
        if o_txt == n_txt:
            continue

        changed_files.append(rel)
        o_doc, _ = parse_yaml_structural(o_txt or "", rel)
        n_doc, _ = parse_yaml_structural(n_txt or "", rel)

        # Permission elevation
        o_perm = _normalize_permissions(o_doc.get("permissions"))
        n_perm = _normalize_permissions(n_doc.get("permissions"))
        if _is_permission_elevated(o_perm, n_perm):
            breaking.append(f"{rel}: permissions elevated ({o_perm} -> {n_perm})")
        elif o_perm != n_perm:
            minor.append(f"{rel}: permissions reduced ({o_perm} -> {n_perm})")

        # Secret changes
        o_sec = set(SECRET_USE_RE.findall(o_txt or ""))
        n_sec = set(SECRET_USE_RE.findall(n_txt or ""))
        if o_sec != n_sec:
            added_s = sorted(n_sec - o_sec)
            removed_s = sorted(o_sec - n_sec)
            if added_s:
                breaking.append(f"{rel}: added secret requirements {added_s}")
            if removed_s:
                breaking.append(f"{rel}: removed secret usage {removed_s}")

        # workflow_call contract changes
        o_on = o_doc.get("on", o_doc.get(True, {}))
        n_on = n_doc.get("on", n_doc.get(True, {}))
        if isinstance(o_on, dict) and isinstance(n_on, dict):
            o_wc = o_on.get("workflow_call")
            n_wc = n_on.get("workflow_call")
            if isinstance(o_wc, dict) and isinstance(n_wc, dict):
                o_in = set((o_wc.get("inputs") or {}).keys()) if isinstance(o_wc.get("inputs"), dict) else set()
                n_in = set((n_wc.get("inputs") or {}).keys()) if isinstance(n_wc.get("inputs"), dict) else set()
                if o_in - n_in:
                    breaking.append(f"{rel}: removed workflow_call inputs {sorted(o_in - n_in)}")
                if n_in - o_in:
                    minor.append(f"{rel}: added workflow_call inputs {sorted(n_in - o_in)}")
                o_out = set((o_wc.get("outputs") or {}).keys()) if isinstance(o_wc.get("outputs"), dict) else set()
                n_out = set((n_wc.get("outputs") or {}).keys()) if isinstance(n_wc.get("outputs"), dict) else set()
                if o_out - n_out:
                    breaking.append(f"{rel}: removed workflow_call outputs {sorted(o_out - n_out)}")
                if n_out - o_out:
                    minor.append(f"{rel}: added workflow_call outputs {sorted(n_out - o_out)}")

        # Job changes
        o_jobs = o_doc.get("jobs") if isinstance(o_doc.get("jobs"), dict) else {}
        n_jobs = n_doc.get("jobs") if isinstance(n_doc.get("jobs"), dict) else {}
        removed_j = sorted(set(o_jobs) - set(n_jobs))
        added_j = sorted(set(n_jobs) - set(o_jobs))
        if removed_j:
            breaking.append(f"{rel}: removed job(s) {removed_j}")
        if added_j:
            minor.append(f"{rel}: added job(s) {added_j}")
            impacted_jobs.extend(f"{rel}:{j}" for j in added_j)
        for j in sorted(set(o_jobs) & set(n_jobs)):
            if o_jobs[j] != n_jobs[j]:
                impacted_jobs.append(f"{rel}:{j}")
                oj_perm = _normalize_permissions((o_jobs[j] or {}).get("permissions"))
                nj_perm = _normalize_permissions((n_jobs[j] or {}).get("permissions"))
                if _is_permission_elevated(oj_perm, nj_perm):
                    breaking.append(f"{rel}:{j}: job permissions elevated ({oj_perm} -> {nj_perm})")
                else:
                    patch.append(f"{rel}:{j}: updated job steps/config")

        if not (breaking or minor or patch):
            patch.append(f"{rel}: minor YAML/comment change")

    if breaking:
        level = "major"
    elif minor:
        level = "minor"
    elif changed_files or patch:
        level = "patch"
    else:
        level = "none"

    return {
        "classification": level,
        "requiresMilestoneTag": level in ("major", "minor"),
        "addedFiles": added_files,
        "removedFiles": removed_files,
        "changedFiles": changed_files,
        "impactedJobs": sorted(set(impacted_jobs)),
        "breakingChanges": breaking,
        "minorChanges": minor,
        "patchChanges": patch,
    }


def cmd_validate(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    registry = load_registry(repo)
    files = _read_workflows_disk(repo)
    if not files:
        print("ERROR: No workflow files found under .github/workflows or .github/actions.", file=sys.stderr)
        return 1

    all_errors: list[str] = []
    all_warnings: list[str] = []
    release_groups: dict[str, str] = {}

    for rel, txt in files.items():
        is_action = rel.startswith(".github/actions/")
        doc, errs, warns = _validate_single_workflow(rel, txt, registry, is_action=is_action)
        all_errors.extend(errs)
        all_warnings.extend(warns)
        if not is_action:
            conc = doc.get("concurrency")
            if isinstance(conc, dict) and conc.get("group"):
                grp = str(conc["group"])
                role = registry.get("workflows", {}).get(rel, {}).get("role", "")
                if role in ("release-stable", "release-beta"):
                    if grp in release_groups:
                        all_errors.append(
                            f"Concurrency conflict: '{rel}' and '{release_groups[grp]}' share release group '{grp}'."
                        )
                    release_groups[grp] = rel

    # Registry tag prefix & milestone uniqueness check
    prefix = registry.get("tagPrefix", "")
    if prefix != "wf-v":
        all_errors.append(f"workflow-registry.json tagPrefix must be 'wf-v' (got '{prefix}').")
    seen_wf_tags: set[str] = set()
    for m in registry.get("milestones", []):
        v = m.get("workflowVersion", "")
        t = m.get("tag", "")
        if not WF_SEMVER_RE.match(v):
            all_errors.append(f"Invalid workflowVersion '{v}' in registry milestones.")
        if t != f"wf-v{v}":
            all_errors.append(f"Workflow milestone tag '{t}' must equal 'wf-v{v}'.")
        if t in seen_wf_tags:
            all_errors.append(f"Duplicate workflow milestone tag '{t}' in registry.")
        seen_wf_tags.add(t)

    # Check Git tag namespace collisions if inside a Git repo
    code, inside = run_git(repo, "rev-parse", "--is-inside-work-tree")
    if code == 0 and inside == "true":
        tc, tout = run_git(repo, "tag", "--list")
        if tc == 0 and tout:
            tags = {t.strip() for t in tout.splitlines() if t.strip()}
            for t in sorted(tags):
                if t.startswith("wf-v") and t.removeprefix("wf-") in tags:
                    all_errors.append(f"Tag namespace collision: '{t}' vs '{t.removeprefix('wf-')}'.")

    # Optional diff against base ref
    if args.base:
        old_files = _read_workflows_at_ref(repo, args.base)
        if old_files:
            report = classify_workflow_diff(old_files, files, registry)
            print(json.dumps(report, indent=2, ensure_ascii=False))
            if report["breakingChanges"] and args.fail_on_breaking:
                all_errors.append(
                    f"Breaking workflow changes detected vs '{args.base}': {report['breakingChanges']}"
                )

    for w in all_warnings:
        print(f"WARN: {w}", file=sys.stderr)
    if all_errors:
        print(f"Workflow validation FAILED ({len(all_errors)} error(s)):", file=sys.stderr)
        for e in all_errors:
            print(f"  - {e}", file=sys.stderr)
        return 1

    print(
        f"[workflow_lifecycle] OK — validated {len(files)} file(s), "
        f"workflowVersion={registry.get('currentWorkflowVersion')}, "
        f"parser={'PyYAML' if _pyyaml else 'stdlib-structural'}"
    )
    return 0


def cmd_inspect(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    files = _read_workflows_at_ref(repo, args.ref)
    if not files:
        print(f"ERROR: No workflows found at ref '{args.ref}'.", file=sys.stderr)
        return 1
    code, sha = run_git(repo, "rev-parse", args.ref)
    print(json.dumps({"ref": args.ref, "commit": sha if code == 0 else None, "files": sorted(files.keys())}, indent=2))
    return 0


def cmd_diff(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    registry = load_registry(repo)
    old_files = _read_workflows_at_ref(repo, args.from_ref)
    new_files = _read_workflows_disk(repo) if args.to_ref == "WORKTREE" else _read_workflows_at_ref(repo, args.to_ref)
    report = classify_workflow_diff(old_files, new_files, registry)
    report["fromRef"] = args.from_ref
    report["toRef"] = args.to_ref
    print(json.dumps(report, indent=2, ensure_ascii=False))
    return 0


def cmd_tag_check(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    if not WF_SEMVER_RE.match(args.version):
        print(f"ERROR: Workflow version '{args.version}' must match X.Y.Z.", file=sys.stderr)
        return 1
    tag = f"wf-v{args.version}"
    code, inside = run_git(repo, "rev-parse", "--is-inside-work-tree")
    if code == 0 and inside == "true":
        tc, tout = run_git(repo, "tag", "--list")
        tags = {t.strip() for t in tout.splitlines() if t.strip()} if tc == 0 else set()
        if tag in tags:
            print(f"ERROR: Workflow milestone tag '{tag}' already exists.", file=sys.stderr)
            return 1
        if f"v{args.version}" in tags:
            print(
                f"NOTE: App tag 'v{args.version}' exists separately; workflow tag '{tag}' stays isolated.",
                file=sys.stderr,
            )
    print(f"[workflow_lifecycle] tag-check OK — '{tag}' is available and isolated from app 'v*' tags.")
    return 0


def cmd_rollback(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    registry = load_registry(repo)
    tracked = registry.get("trackedPaths", DEFAULT_TRACKED_PATHS)

    code, inside = run_git(repo, "rev-parse", "--is-inside-work-tree")
    if code != 0 or inside != "true":
        print("ERROR: rollback requires a Git repository.", file=sys.stderr)
        return 1

    ref_code, target_sha = run_git(repo, "rev-parse", "--verify", f"{args.to}^{{commit}}")
    if ref_code != 0:
        print(f"ERROR: Target ref '{args.to}' could not be resolved to a commit.", file=sys.stderr)
        return 1

    _, before_sha = run_git(repo, "rev-parse", "HEAD")
    existing_paths: list[str] = []
    for p in tracked:
        c_tree, out_tree = run_git(repo, "ls-tree", "-r", "--name-only", target_sha, "--", p)
        if c_tree == 0 and out_tree.strip():
            existing_paths.append(p)

    if not existing_paths:
        print(f"ERROR: No tracked workflow paths exist at ref '{args.to}'.", file=sys.stderr)
        return 1

    diff_preview = classify_workflow_diff(
        _read_workflows_disk(repo),
        _read_workflows_at_ref(repo, target_sha),
        registry,
    )

    result = {
        "mode": "apply" if args.apply else "dry-run",
        "beforeCommit": before_sha,
        "targetRef": args.to,
        "targetCommit": target_sha,
        "restoredPaths": existing_paths,
        "diff": diff_preview,
        "touchesAppSource": False,
        "movesTags": False,
    }

    if not args.apply:
        print(json.dumps(result, indent=2, ensure_ascii=False))
        print("[workflow_lifecycle] Dry-run complete. Pass --apply to restore only workflow/CI paths.")
        return 0

    # Check out ONLY tracked workflow paths — never touches app source, never moves tags, keeps Git history intact.
    restore_cmd = ["checkout", target_sha, "--", *existing_paths]
    rc, rout = run_git(repo, *restore_cmd)
    if rc != 0:
        print(f"ERROR: Failed to restore workflow paths: {rout}", file=sys.stderr)
        return 1

    # Also remove any workflow files added after target_sha that shouldn't linger
    current_disk = _read_workflows_disk(repo)
    target_files = _read_workflows_at_ref(repo, target_sha)
    removed_extra: list[str] = []
    for rel in sorted(set(current_disk) - set(target_files)):
        extra_path = repo / rel
        if extra_path.is_file():
            extra_path.unlink()
            removed_extra.append(rel)

    result["removedAddedFiles"] = removed_extra
    result["nextStep"] = (
        f"Review 'git status' and 'git diff --cached', then commit cleanly "
        f"(e.g. git commit -m \"ci: rollback workflows to {args.to} (from {before_sha[:8]})\")."
    )
    print(json.dumps(result, indent=2, ensure_ascii=False))
    return 0


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="Nexo4K GitHub Workflow Lifecycle CLI")
    p.add_argument("--repo", default=".", help="Path to repository root")
    sub = p.add_subparsers(dest="cmd", required=True)

    v = sub.add_parser("validate", help="Validate workflow YAML, jobs, permissions, secrets, and pinning")
    v.add_argument("--base", default=None, help="Git ref to diff against for breaking-change detection")
    v.add_argument("--fail-on-breaking", action="store_true", help="Exit non-zero if breaking changes detected vs --base")
    v.set_defaults(func=cmd_validate)

    i = sub.add_parser("inspect", help="Inspect workflow files at any Git commit/tag")
    i.add_argument("--ref", required=True)
    i.set_defaults(func=cmd_inspect)

    d = sub.add_parser("diff", help="Compare two workflow versions and classify impact")
    d.add_argument("--from", dest="from_ref", required=True)
    d.add_argument("--to", dest="to_ref", default="WORKTREE")
    d.set_defaults(func=cmd_diff)

    t = sub.add_parser("tag-check", help="Validate wf-vX.Y.Z workflow milestone tag")
    t.add_argument("--version", required=True)
    t.set_defaults(func=cmd_tag_check)

    r = sub.add_parser("rollback", help="Independently roll back workflow/CI files to a prior ref")
    r.add_argument("--to", required=True, help="Commit SHA or wf-v* tag to restore workflows from")
    r.add_argument("--apply", action="store_true", help="Apply rollback to working tree (default is dry-run)")
    r.set_defaults(func=cmd_rollback)

    return p


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
