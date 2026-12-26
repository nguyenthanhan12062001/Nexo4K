#!/usr/bin/env python3
"""
Automated self-test suite for Nexo4K App Versioning & Workflow Lifecycle.
Runs exclusively against temporary disposable Git repositories (never modifies
the real repository state or tags).
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
WF_CLI = REPO_ROOT / "scripts" / "ci" / "workflow_lifecycle.py"
REL_CLI = REPO_ROOT / "scripts" / "ci" / "release_tools.py"


def run(cmd: list[str], cwd: Path, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    merged = os.environ.copy()
    if env:
        merged.update(env)
    return subprocess.run(cmd, cwd=str(cwd), env=merged, capture_output=True, text=True, encoding="utf-8")


def git(cwd: Path, *args: str) -> subprocess.CompletedProcess[str]:
    p = run(["git", *args], cwd)
    if p.returncode != 0:
        raise AssertionError(f"git {' '.join(args)} failed:\n{p.stdout}\n{p.stderr}")
    return p


def init_repo(path: Path) -> None:
    path.mkdir(parents=True, exist_ok=True)
    git(path, "init", "-b", "main")
    git(path, "config", "user.name", "Test Bot")
    git(path, "config", "user.email", "test@example.com")


def copy_ci_files(dst: Path) -> None:
    for rel in (".github", "scripts/ci", "version.json", "version.schema.json"):
        src = REPO_ROOT / rel
        target = dst / rel
        if src.is_dir():
            if target.exists():
                shutil.rmtree(target)
            shutil.copytree(src, target)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, target)


def run_gradle_validate_on_repo(repo_dir: Path, channel: str = "stable", extra: list[str] | None = None) -> subprocess.CompletedProcess[str]:
    """
    Runs the REAL Gradle ValidateAppVersionTask from buildSrc/src/main/kotlin/NexoVersioning.kt
    inside a minimal Gradle sandbox (zero Android SDK overhead) to verify exact Gradle enforcement.
    """
    bs_dst = repo_dir / "buildSrc"
    if not bs_dst.exists():
        shutil.copytree(REPO_ROOT / "buildSrc", bs_dst)
    (repo_dir / "settings.gradle.kts").write_text('rootProject.name = "nexo-ver-test"\n', encoding="utf-8")
    (repo_dir / "build.gradle.kts").write_text(
        """
        val validateAppVersion = tasks.register<ValidateAppVersionTask>("validateAppVersion") {
          versionFile.set(layout.projectDirectory.file("version.json"))
          requestedChannel.set(providers.gradleProperty("releaseChannel").orElse("stable").map { it.lowercase() })
          verifyGitHistoryForced.set(providers.gradleProperty("verifyGitVersionHistory").map { it.equals("true", ignoreCase = true) }.orElse(false))
          verifyTagNotExists.set(providers.gradleProperty("verifyTagNotExists").map { it.equals("true", ignoreCase = true) }.orElse(false))
          ciEnvironment.set(false)
          repoRootPath.set(layout.projectDirectory.asFile.absolutePath)
          outputs.upToDateWhen { false }
        }
        """.strip() + "\n",
        encoding="utf-8",
    )
    cmd = [
        str(REPO_ROOT / "gradlew"),
        "--offline",
        "--no-daemon",
        "-p",
        str(repo_dir),
        ":validateAppVersion",
        f"-PreleaseChannel={channel}",
        "-PverifyGitVersionHistory=true",
        *(extra or []),
    ]
    return run(cmd, repo_dir)


def test_real_project_workflows() -> None:
    p = run([sys.executable, str(WF_CLI), "--repo", str(REPO_ROOT), "validate"], REPO_ROOT)
    assert p.returncode == 0, f"Real workflow validation failed:\n{p.stdout}\n{p.stderr}"
    print("[PASS] real repo: all workflows & composite actions pass governance validation")


def test_real_release_tools() -> None:
    version_data = json.loads((REPO_ROOT / "version.json").read_text(encoding="utf-8"))
    stable = version_data["channels"]["stable"]
    stable_name = stable["latestVersionName"]
    stable_code = stable["latestVersionCode"]
    stable_tag = f"v{stable_name}"

    p_ok = run(
        [sys.executable, str(REL_CLI), "--repo", str(REPO_ROOT), "verify-readiness", "--channel", "stable", "--expected-tag", stable_tag],
        REPO_ROOT,
    )
    assert p_ok.returncode == 0, p_ok.stderr

    p_beta_empty = run(
        [sys.executable, str(REL_CLI), "--repo", str(REPO_ROOT), "verify-readiness", "--channel", "beta"],
        REPO_ROOT,
    )
    assert p_beta_empty.returncode != 0, "Expected empty beta channel readiness check to fail"

    with tempfile.TemporaryDirectory() as td:
        tmp = Path(td)
        notes = tmp / "notes.md"
        p_notes = run(
            [sys.executable, str(REL_CLI), "--repo", str(REPO_ROOT), "changelog-entry", "--channel", "stable", "--out", str(notes)],
            REPO_ROOT,
        )
        assert p_notes.returncode == 0, p_notes.stderr
        txt = notes.read_text(encoding="utf-8")
        assert f"Nexo4K {stable_name} (code {stable_code}) — STABLE" in txt
        assert "BETA" not in txt.upper() or "wf-v" in txt

        prov = tmp / "prov.json"
        p_prov = run(
            [
                sys.executable,
                str(REL_CLI),
                "--repo",
                str(REPO_ROOT),
                "provenance",
                "--channel",
                "stable",
                "--workflow-file",
                ".github/workflows/ci.yml",
                "--job-result",
                "success",
                "--artifact",
                str(notes),
                "--out",
                str(prov),
            ],
            REPO_ROOT,
        )
        assert p_prov.returncode == 0, p_prov.stderr
        pdata = json.loads(prov.read_text(encoding="utf-8"))
        assert pdata["workflow"]["workflowMilestoneTag"] == "wf-v1.0.0"
        assert pdata["app"]["versionName"] == stable_name
        assert pdata["app"]["versionCode"] == stable_code
        assert len(pdata["externalActions"]) >= 5
        assert len(pdata["artifacts"]) == 1

    # Signing secret checks (fake dummy values only in test env!)
    p_sec_ok = run(
        [sys.executable, str(REL_CLI), "verify-secrets", "--expected-alias", "upload"],
        REPO_ROOT,
        env={
            "RELEASE_KEYSTORE_BASE64": "dGVzdA==",
            "RELEASE_STORE_PASSWORD": "dummy-store-password",
            "RELEASE_KEY_PASSWORD": "dummy-key-password",
            "RELEASE_KEY_ALIAS": "upload",
        },
    )
    assert p_sec_ok.returncode == 0, p_sec_ok.stderr

    p_sec_bad_alias = run(
        [sys.executable, str(REL_CLI), "verify-secrets", "--expected-alias", "upload"],
        REPO_ROOT,
        env={
            "RELEASE_KEYSTORE_BASE64": "dGVzdA==",
            "RELEASE_STORE_PASSWORD": "dummy-store-password",
            "RELEASE_KEY_PASSWORD": "dummy-key-password",
            "RELEASE_KEY_ALIAS": "wrong-alias",
        },
    )
    assert p_sec_bad_alias.returncode != 0, "Expected mismatched RELEASE_KEY_ALIAS to fail"
    print("[PASS] real repo: release_tools readiness, notes isolation, provenance, and secret checks")


def test_workflow_negative_cases() -> None:
    with tempfile.TemporaryDirectory() as td:
        tmp = Path(td)
        copy_ci_files(tmp)

        # 1. Tab indentation
        wf = tmp / ".github/workflows/bad.yml"
        wf.write_text("name: Bad\non: push\npermissions:\n\tcontents: read\njobs:\n  a:\n    runs-on: ubuntu-latest\n", encoding="utf-8")
        assert run([sys.executable, str(WF_CLI), "--repo", str(tmp), "validate"], tmp).returncode != 0
        wf.unlink()

        # 2. Cyclic job dependency
        wf.write_text(
            "name: Cycle\non: push\npermissions:\n  contents: read\njobs:\n  a:\n    needs: b\n    runs-on: ubuntu-latest\n  b:\n    needs: a\n    runs-on: ubuntu-latest\n",
            encoding="utf-8",
        )
        p = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "validate"], tmp)
        assert p.returncode != 0 and "cyclic" in p.stderr.lower(), p.stderr
        wf.unlink()

        # 3. Unpinned external action
        wf.write_text(
            "name: Unpinned\non: push\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-latest\n    steps:\n      - uses: actions/checkout@v4\n",
            encoding="utf-8",
        )
        p = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "validate"], tmp)
        assert p.returncode != 0 and "40-char" in p.stderr, p.stderr
        wf.unlink()

        # 4. Unapproved secret & write-all permissions
        wf.write_text(
            "name: BadSec\non: push\npermissions: write-all\njobs:\n  a:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ${{ secrets.UNKNOWN_SECRET }}\n",
            encoding="utf-8",
        )
        p = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "validate"], tmp)
        assert p.returncode != 0 and "write-all" in p.stderr and "UNKNOWN_SECRET" in p.stderr, p.stderr
        wf.unlink()

    print("[PASS] workflow governance: rejects bad YAML, cyclic needs, unpinned action, write-all, unknown secret")


def test_workflow_diff_and_independent_rollback() -> None:
    with tempfile.TemporaryDirectory() as td:
        tmp = Path(td)
        init_repo(tmp)
        copy_ci_files(tmp)
        app_file = tmp / "app_source.txt"
        app_file.write_text("app-v1\n", encoding="utf-8")
        git(tmp, "add", ".")
        git(tmp, "commit", "-m", "initial")
        git(tmp, "tag", "-a", "wf-v1.0.0", "-m", "Initial workflow")
        git(tmp, "tag", "-a", "v1.0.0", "-m", "Initial app")

        # Mutate app source AND break/change a workflow (elevate permissions = major breaking)
        app_file.write_text("app-v2-must-stay\n", encoding="utf-8")
        ci_file = tmp / ".github/workflows/ci.yml"
        ci_orig = ci_file.read_text(encoding="utf-8")
        ci_file.write_text(ci_orig.replace("contents: read", "contents: write", 1), encoding="utf-8")
        git(tmp, "add", ".")
        git(tmp, "commit", "-m", "app v2 + workflow breaking change")

        # Check diff classification
        pd = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "diff", "--from", "wf-v1.0.0", "--to", "HEAD"], tmp)
        assert pd.returncode == 0, pd.stderr
        ddata = json.loads(pd.stdout)
        assert ddata["classification"] == "major", ddata
        assert len(ddata["breakingChanges"]) >= 1

        # Add an extra workflow file after wf-v1.0.0 to ensure rollback removes it cleanly
        extra = tmp / ".github/workflows/temp-extra.yml"
        extra.write_text("name: Extra\non: workflow_dispatch\npermissions:\n  contents: read\njobs:\n  x:\n    runs-on: ubuntu-latest\n", encoding="utf-8")
        git(tmp, "add", ".")
        git(tmp, "commit", "-m", "add extra workflow")

        # Verify rollback dry-run
        pr_dry = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "rollback", "--to", "wf-v1.0.0"], tmp)
        assert pr_dry.returncode == 0, pr_dry.stderr
        assert json.loads(pr_dry.stdout.splitlines()[0] if False else pr_dry.stdout.split("\n[workflow_lifecycle]")[0])["mode"] == "dry-run"

        # Apply rollback
        pr_app = run([sys.executable, str(WF_CLI), "--repo", str(tmp), "rollback", "--to", "wf-v1.0.0", "--apply"], tmp)
        assert pr_app.returncode == 0, pr_app.stderr

        # App source MUST remain untouched, tags MUST remain intact, workflow restored, extra removed
        assert app_file.read_text(encoding="utf-8") == "app-v2-must-stay\n"
        assert "contents: read" in ci_file.read_text(encoding="utf-8")
        assert not extra.exists()
        tags = git(tmp, "tag", "--list").stdout.splitlines()
        assert "v1.0.0" in tags and "wf-v1.0.0" in tags

        # Tag check collision vs isolation
        assert run([sys.executable, str(WF_CLI), "--repo", str(tmp), "tag-check", "--version", "1.0.0"], tmp).returncode != 0
        assert run([sys.executable, str(WF_CLI), "--repo", str(tmp), "tag-check", "--version", "1.1.0"], tmp).returncode == 0

    print("[PASS] workflow lifecycle: diff classification (major), independent rollback preserves app source & tags")


def test_app_version_scenarios_gradle() -> None:
    if os.environ.get("SKIP_GRADLE_SANDBOX_TEST") == "1":
        print("[SKIP] Gradle sandbox test skipped by env")
        return

    with tempfile.TemporaryDirectory() as td:
        tmp = Path(td)
        init_repo(tmp)
        copy_ci_files(tmp)
        (tmp / "version.json").write_text(
            json.dumps(
                {
                    "schemaVersion": 1,
                    "appId": "com.nexo.ai4k",
                    "tagPrefix": {"stable": "v", "beta": "v"},
                    "channels": {
                        "stable": {
                            "latestVersionName": "1.0.0",
                            "latestVersionCode": 1,
                            "minSupportedVersionCode": 1,
                            "status": "active",
                            "updatePolicy": "optional",
                        },
                        "beta": {
                            "latestVersionName": None,
                            "latestVersionCode": None,
                            "minSupportedVersionCode": 1,
                            "status": "empty",
                            "updatePolicy": "optional",
                        },
                    },
                    "releases": [
                        {
                            "versionName": "1.0.0",
                            "versionCode": 1,
                            "channel": "stable",
                            "tag": "v1.0.0",
                            "status": "draft",
                            "commit": None,
                            "releaseDate": "2026-12-26",
                            "minSupportedVersionCode": 1,
                            "updateRequired": False,
                            "releaseNotes": {
                                "vi": ["Bản khởi tạo 1.0.0."],
                                "en": ["Initial 1.0.0 release."],
                            },
                        }
                    ],
                },
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )
        git(tmp, "add", ".")
        git(tmp, "commit", "-m", "initial v1.0.0 draft")

        # 1. Valid initial check (draft v1.0.0, tag not created yet)
        p = run_gradle_validate_on_repo(tmp, "stable", ["-PverifyTagNotExists=true"])
        assert p.returncode == 0, f"Initial validateAppVersion failed:\n{p.stdout}\n{p.stderr}"

        # Tag v1.0.0 on this commit
        git(tmp, "tag", "-a", "v1.0.0", "-m", "Stable 1.0.0")
        v1_sha = git(tmp, "rev-parse", "HEAD").stdout.strip()

        # Duplicate tag must fail with verifyTagNotExists=true
        p_dup_tag = run_gradle_validate_on_repo(tmp, "stable", ["-PverifyTagNotExists=true"])
        assert p_dup_tag.returncode != 0 and "already exists" in (p_dup_tag.stdout + p_dup_tag.stderr), p_dup_tag.stdout + p_dup_tag.stderr

        # 2. Mark v1.0.0 released + add Beta 1.1.0-beta.1 (code 2) — Stable stays 1.0.0!
        vf = tmp / "version.json"
        data = json.loads(vf.read_text(encoding="utf-8"))
        data["releases"][0]["status"] = "released"
        data["releases"][0]["commit"] = v1_sha
        data["channels"]["beta"] = {
            "latestVersionName": "1.1.0-beta.1",
            "latestVersionCode": 2,
            "minSupportedVersionCode": 1,
            "status": "active",
            "updatePolicy": "optional",
        }
        data["releases"].append({
            "versionName": "1.1.0-beta.1",
            "versionCode": 2,
            "channel": "beta",
            "tag": "v1.1.0-beta.1",
            "status": "draft",
            "commit": None,
            "releaseDate": "2026-12-27",
            "minSupportedVersionCode": 1,
            "updateRequired": False,
            "releaseNotes": {"vi": ["Thử nghiệm Beta 1."], "en": ["Beta 1 test build."]},
        })
        vf.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
        git(tmp, "add", "version.json")
        git(tmp, "commit", "-m", "release: promote v1.0.0 & start beta 1.1.0-beta.1")
        assert run_gradle_validate_on_repo(tmp, "beta").returncode == 0
        assert run_gradle_validate_on_repo(tmp, "stable").returncode == 0

        # 3. Allow amending releaseNotes of already-released v1.0.0 without new versionCode
        good_data = json.loads(vf.read_text(encoding="utf-8"))
        good_data["releases"][0]["releaseNotes"]["vi"].append("Bổ sung ghi chú sửa chính tả.")
        vf.write_text(json.dumps(good_data, indent=2) + "\n", encoding="utf-8")
        git(tmp, "add", "version.json")
        git(tmp, "commit", "-m", "docs: amend v1.0.0 changelog")
        p_amend = run_gradle_validate_on_repo(tmp, "stable")
        assert p_amend.returncode == 0, f"Changelog amendment should be allowed:\n{p_amend.stdout}\n{p_amend.stderr}"

        # 4. Duplicate versionCode (2) for Stable 1.1.0 -> MUST FAIL
        bad = json.loads(vf.read_text(encoding="utf-8"))
        bad["channels"]["stable"]["latestVersionName"] = "1.1.0"
        bad["channels"]["stable"]["latestVersionCode"] = 2
        bad["releases"].append({
            "versionName": "1.1.0",
            "versionCode": 2,
            "channel": "stable",
            "tag": "v1.1.0",
            "status": "draft",
            "commit": None,
            "releaseDate": "2026-12-28",
            "minSupportedVersionCode": 1,
            "updateRequired": False,
            "releaseNotes": {"vi": ["Dup code."], "en": ["Dup code."]},
        })
        vf.write_text(json.dumps(bad, indent=2) + "\n", encoding="utf-8")
        p_dup = run_gradle_validate_on_repo(tmp, "stable")
        assert p_dup.returncode != 0 and "Duplicate versionCode" in (p_dup.stdout + p_dup.stderr)

        # 5. Lowered versionCode (change beta 2 -> 1) / mutate released v1.0.0 code (1 -> 9) -> MUST FAIL
        bad2 = json.loads(json.dumps(good_data))
        bad2["releases"][0]["versionCode"] = 9
        bad2["channels"]["stable"]["latestVersionCode"] = 9
        vf.write_text(json.dumps(bad2, indent=2) + "\n", encoding="utf-8")
        p_mut = run_gradle_validate_on_repo(tmp, "stable")
        assert p_mut.returncode != 0 and "changed versionCode" in (p_mut.stdout + p_mut.stderr)

        # 6. Regression (remove beta entry so max drops from 2 -> 1) -> MUST FAIL
        bad3 = json.loads(json.dumps(good_data))
        bad3["releases"] = [bad3["releases"][0]]
        bad3["channels"]["beta"] = {
            "latestVersionName": None,
            "latestVersionCode": None,
            "minSupportedVersionCode": 1,
            "status": "empty",
            "updatePolicy": "optional",
        }
        vf.write_text(json.dumps(bad3, indent=2) + "\n", encoding="utf-8")
        p_reg = run_gradle_validate_on_repo(tmp, "stable")
        assert p_reg.returncode != 0 and "regression" in (p_reg.stdout + p_reg.stderr).lower()

        # 7. Restore good_data, then test shallow clone rejection!
        vf.write_text(json.dumps(good_data, indent=2) + "\n", encoding="utf-8")
        shallow = Path(td) / "shallow_clone"
        git(tmp, "clone", "--depth", "1", f"file://{tmp}", str(shallow))
        copy_ci_files(shallow)
        (shallow / "version.json").write_text(vf.read_text(encoding="utf-8"), encoding="utf-8")
        p_shallow = run_gradle_validate_on_repo(shallow, "stable")
        assert p_shallow.returncode != 0 and "shallow" in (p_shallow.stdout + p_shallow.stderr).lower(), p_shallow.stdout + p_shallow.stderr

        # 8. Reject double-digit minor/patch (e.g. 1.0.10 or 1.10.0) under 0..9 rollover rules
        bad4 = json.loads(json.dumps(good_data))
        bad4["channels"]["stable"]["latestVersionName"] = "1.0.10"
        bad4["channels"]["stable"]["latestVersionCode"] = 99
        bad4["releases"].append({
            "versionName": "1.0.10",
            "versionCode": 99,
            "channel": "stable",
            "tag": "v1.0.10",
            "status": "draft",
            "commit": None,
            "releaseDate": "2026-12-28",
            "minSupportedVersionCode": 1,
            "updateRequired": False,
            "releaseNotes": {"vi": ["Invalid double digit."], "en": ["Invalid double digit."]},
        })
        vf.write_text(json.dumps(bad4, indent=2) + "\n", encoding="utf-8")
        p_digit = run_gradle_validate_on_repo(tmp, "stable")
        assert p_digit.returncode != 0 and "0..9" in (p_digit.stdout + p_digit.stderr)

    print("[PASS] Gradle validateAppVersion: valid bump, Beta/Stable isolation, changelog amend, dup code, identity mutate, regression, dup tag, shallow clone, 0..9 digit cap")


def test_version_rollover_rules() -> None:
    sys.path.insert(0, str(REPO_ROOT / "scripts" / "ci"))
    import release_tools  # type: ignore

    assert release_tools.compute_next_version("1.0.0", "patch") == "1.0.1"
    assert release_tools.compute_next_version("1.0.9", "patch") == "1.1.0"
    assert release_tools.compute_next_version("1.9.9", "patch") == "2.0.0"
    assert release_tools.compute_next_version("1.0.1", "major") == "1.1.0"
    assert release_tools.compute_next_version("1.9.0", "major") == "2.0.0"
    print("[PASS] version rollover math: patch 1.0.x, carryover 1.0.9->1.1.0, major 1.9.0->2.0.0")


def main() -> int:
    test_real_project_workflows()
    test_real_release_tools()
    test_version_rollover_rules()
    test_workflow_negative_cases()
    test_workflow_diff_and_independent_rollback()
    test_app_version_scenarios_gradle()
    print("\nALL VERSIONING & WORKFLOW LIFECYCLE TESTS PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
