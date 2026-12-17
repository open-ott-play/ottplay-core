"""Public compiler payload integrity and qualification/delivery separation."""

import copy
import hashlib
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import yaml

from scripts import change_scope, version_plan

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "package_core_release", ROOT / "scripts/package_core_release.py"
)
PACKAGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PACKAGE)


class CoreReleaseTests(unittest.TestCase):
    def fixture(self, root):
        dist = root / "shared-core/dist"
        dist.mkdir(parents=True)
        content = {
            "ottplay-core.js": b"compiled JS",
            "ottplay-core.d.ts": b"export type Core = string;",
            "ottplay-core.jar": b"compiled JVM",
            "ottplay-core.LICENSE.txt": b"Original license notices",
        }
        manifest = {
            "schema": 1,
            "name": "ottplay-shared-core",
            "version": "0.1.0-rc.1",
            "artifacts": {
                name: {"sha256": hashlib.sha256(raw).hexdigest(), "bytes": len(raw)}
                for name, raw in content.items()
            },
        }
        for name, raw in content.items():
            (dist / name).write_bytes(raw)
        (dist / PACKAGE.MANIFEST).write_text(json.dumps(manifest))
        (dist / ".env").write_text("private sentinel")
        (root / "shared-core/package.json").write_text(
            json.dumps({"version": "0.1.0-rc.1"})
        )
        return dist

    def test_only_compiler_inventory_is_published_and_existing_output_is_preserved(
        self,
    ):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = self.fixture(root)
            output = root / "release-dist"
            PACKAGE.stage(root, output)
            self.assertEqual(
                {p.name for p in output.iterdir()},
                PACKAGE.ARTIFACTS | {PACKAGE.MANIFEST, "SHA256SUMS"},
            )
            self.assertEqual(
                (output / "ottplay-core.LICENSE.txt").read_bytes(),
                (dist / "ottplay-core.LICENSE.txt").read_bytes(),
            )
            with self.assertRaisesRegex(ValueError, "Refusing to replace"):
                PACKAGE.stage(root, output)

    def test_stale_corrupt_or_linked_compiler_payload_never_creates_release(self):
        for mode in ("version", "bytes", "symlink", "inventory"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                dist = self.fixture(root)
                if mode == "version":
                    (root / "shared-core/package.json").write_text(
                        '{"version":"0.1.0-rc.2"}'
                    )
                elif mode == "bytes":
                    (dist / "ottplay-core.jar").write_bytes(b"corrupted")
                elif mode == "symlink":
                    (dist / "ottplay-core.js").unlink()
                    (dist / "ottplay-core.js").symlink_to(dist / ".env")
                else:
                    path = dist / PACKAGE.MANIFEST
                    data = json.loads(path.read_text())
                    data["artifacts"][".env"] = {}
                    path.write_text(json.dumps(data))
                output = root / "release-dist"
                with self.assertRaises(ValueError):
                    PACKAGE.stage(root, output)
                self.assertFalse(output.exists())

    def test_local_package_command_checks_plan_before_building_or_staging(self):
        for mode in ("valid", "valid-beta", "missing", "wrong-source", "wrong-channel", "wrong-version"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                dist = self.fixture(root)
                policy = json.loads((ROOT / ".release-policy.json").read_text())
                inputs = {item["path"] for item in policy["versioning"]["files"]}
                inputs.update(
                    {
                        ".release-policy.json",
                        "scripts/release.py",
                        "scripts/version_plan.py",
                        "scripts/version_state.py",
                        "scripts/release_version_adapter.py",
                        "scripts/release_control.py",
                        "scripts/async_process.py",
                        "scripts/package-release.sh",
                        "scripts/package_core_release.py",
                    }
                )
                for relative in inputs:
                    target = root / relative
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes((ROOT / relative).read_bytes())
                manifest_path = dist / PACKAGE.MANIFEST
                manifest = json.loads(manifest_path.read_text())
                manifest["version"] = "0.1.0"
                manifest_path.write_text(json.dumps(manifest))
                subprocess.run(["git", "init", "-q", str(root)], check=True)
                subprocess.run(["git", "add", "."], cwd=root, check=True)
                subprocess.run(
                    [
                        "git",
                        "-c",
                        "user.name=Fixture",
                        "-c",
                        "user.email=fixture@example.invalid",
                        "-c",
                        "commit.gpgsign=false",
                        "commit",
                        "-qm",
                        "fixture",
                    ],
                    cwd=root,
                    check=True,
                )
                source = subprocess.check_output(
                    ["git", "rev-parse", "HEAD"], cwd=root, text=True
                ).strip()
                channel = "beta" if mode == "valid-beta" else "rc"
                plan = version_plan.create_plan("0.1.0", channel, 1, source, policy)
                # Fixture versions must follow their own plan, independently of
                # whichever release base is currently committed in the project.
                version_plan.sync_versions(root, policy, plan)
                manifest["version"] = version_plan.projections(plan)["package"]
                manifest_path.write_text(json.dumps(manifest))
                if mode == "wrong-source":
                    plan["source_sha"] = "a" * 40
                if mode == "wrong-channel":
                    plan = version_plan.create_plan("0.1.0", "beta", 1, source, policy)
                if mode == "wrong-version":
                    package_path = root / "shared-core/package.json"
                    package = json.loads(package_path.read_text())
                    package["version"] = "0.0.0"
                    package_path.write_text(json.dumps(package))
                if mode != "missing":
                    (root / ".release-plan.json").write_text(json.dumps(plan))
                tools = root / "fixture-tools"
                tools.mkdir()
                (tools / "python3").symlink_to(sys.executable)
                npm = tools / "npm"
                npm.write_text('#!/bin/sh\nprintf "%s\n" "$*" >> npm-invocations.txt\n')
                npm.chmod(0o755)
                environment = os.environ.copy()
                environment.pop("RELEASE_VERSION_PLAN", None)
                environment["PATH"] = str(tools) + os.pathsep + environment["PATH"]
                result = subprocess.run(
                    [
                        sys.executable,
                        "scripts/release.py",
                        "package",
                        "--version",
                        "0.1.0",
                        "--channel",
                        channel,
                    ],
                    cwd=root,
                    env=environment,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                if mode in {"valid", "valid-beta"}:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(
                        len((root / "npm-invocations.txt").read_text().splitlines()), 4
                    )
                    self.assertEqual(
                        (root / "release-dist/ottplay-core.jar").read_bytes(),
                        b"compiled JVM",
                    )
                else:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertFalse((root / "npm-invocations.txt").exists())
                    self.assertFalse((root / "release-dist").exists())

    def test_rc_version_sync_preserves_locked_kotlin_dependencies(self):
        policy = json.loads((ROOT / ".release-policy.json").read_text())
        lock_path = Path("shared-core/kotlin-js-store/package-lock.json")
        original = json.loads((ROOT / lock_path).read_text())
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            paths = {item["path"] for item in policy["versioning"]["files"]}
            paths.add(str(lock_path))
            for relative in paths:
                destination = root / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes((ROOT / relative).read_bytes())
            plan = version_plan.create_plan("0.1.1", "rc", 1, "a" * 40, policy)
            version_plan.sync_versions(root, policy, plan)
            actual = json.loads((root / lock_path).read_text())
            self.assertEqual(actual["version"], "0.1.1")
            for workspace in ("", "packages/OttPlayCore", "packages/OttPlayCore-test"):
                self.assertEqual(actual["packages"][workspace]["version"], "0.1.1")
            expected = copy.deepcopy(original)
            expected["version"] = "0.1.1"
            for workspace in ("", "packages/OttPlayCore", "packages/OttPlayCore-test"):
                expected["packages"][workspace]["version"] = "0.1.1"
            self.assertEqual(actual, expected)
            version_plan.sync_versions(root, policy, plan, check=True)

    def test_final_packaged_javascript_receives_full_browser_qualification(self):
        jobs = yaml.safe_load((ROOT / ".github/workflows/release-build.yml").read_text())["jobs"]
        browser = jobs["browser-release"]
        self.assertEqual(browser["needs"], "package")
        self.assertEqual(jobs["package"]["outputs"]["browser-artifact-id"],
                         "${{ steps.assets.outputs.artifact-id }}")
        self.assertEqual(browser["with"]["browser-artifact-id"],
                         "${{ needs.package.outputs.browser-artifact-id }}")
        self.assertEqual(browser["with"]["browser-extended"], "${{ inputs.channel == 'rc' || inputs.channel == 'stable' }}")
        self.assertEqual(browser["with"]["browser-release-channel"], "${{ inputs.channel }}")
        self.assertEqual(browser["with"]["browser-evidence-prefix"], "browser-release")
        self.assertIn("prepare-browser-candidate.cjs", browser["with"]["browser-prepare-command"])
        self.assertNotIn("pack:core", browser["with"]["browser-prepare-command"])

    def test_release_qualification_matches_existing_checks_and_has_no_delivery(self):
        original = yaml.safe_load((ROOT / ".github/workflows/core.yml").read_text())
        qualification = yaml.safe_load(
            (ROOT / ".github/workflows/core-release-validation.yml").read_text()
        )
        expected = {
            name: copy.deepcopy(original["jobs"][name])
            for name in ("scope", "portable", "browser-client", "browser-compatibility", "wire-contracts")
        }
        expected["scope"]["with"]["force-full"] = "${{ inputs.force-full }}"
        expected["scope"]["with"]["required-paths"] = '["CHANGELOG.md"]'
        expected["scope"]["with"]["documentation-paths"] = (
            '["GOVERNANCE.md", "ROADMAP.md", '
            + expected["scope"]["with"]["documentation-paths"][1:]
        )
        # The required PR/release route does not inherit the standalone deduplication.
        expected["browser-compatibility"]["if"] = (
            "${{ (needs.scope.outputs.run != 'false' || needs.scope.outputs.reason != 'documentation-only')"
            " && needs.scope.outputs.platform != 'false' }}"
        )
        expected["browser-compatibility"]["with"]["browser-extended"] = False
        self.assertEqual(qualification["jobs"], expected)
        self.assertEqual(qualification["permissions"], {"contents": "read"})
        self.assertEqual(
            set(qualification.get("on", qualification.get(True))), {"workflow_call"}
        )
        self.assertNotIn("deliver", qualification["jobs"])

    def test_pr_qualification_has_one_workflow_entry_point(self):
        delivery = yaml.safe_load((ROOT / ".github/workflows/core.yml").read_text())
        required = yaml.safe_load((ROOT / ".github/workflows/quality-gate.yml").read_text())
        delivery_events = delivery.get("on", delivery.get(True))
        required_events = required.get("on", required.get(True))
        self.assertEqual(set(delivery_events), {"push", "workflow_dispatch"})
        self.assertEqual(delivery_events["push"]["branches"], ["main"])
        self.assertTrue({"pull_request", "merge_group", "workflow_call"}.issubset(required_events))
        self.assertEqual(required["jobs"]["check-0"]["uses"],
                         "./.github/workflows/core-release-validation.yml")
        self.assertIn("check-0", required["jobs"]["gate"]["needs"])
        self.assertEqual(delivery["jobs"]["deliver"]["with"]["source-workflow"],
                         ".github/workflows/core.yml")

    def test_browser_deduplication_preserves_required_pr_and_delivery_routes(self):
        original = yaml.safe_load((ROOT / ".github/workflows/core.yml").read_text())
        required = yaml.safe_load((ROOT / ".github/workflows/quality-gate.yml").read_text())
        browser = original["jobs"]["browser-compatibility"]
        self.assertEqual(browser["if"],
            "${{ github.event_name != 'pull_request' && github.event_name != 'merge_group' && "
            "(needs.scope.outputs.run != 'false' || needs.scope.outputs.reason != 'documentation-only') && "
            "needs.scope.outputs.platform != 'false' }}")
        self.assertEqual(browser["with"]["browser-extended"],
            "${{ github.event_name == 'workflow_dispatch' || github.event_name == 'schedule' }}")
        self.assertTrue({"pull_request", "merge_group"}.issubset(required.get("on", required.get(True))))
        self.assertEqual(required["jobs"]["check-0"]["uses"],
                         "./.github/workflows/core-release-validation.yml")
        self.assertIn("check-0", required["jobs"]["gate"]["needs"])
        # Delivery still waits for successful local browser jobs on push/manual runs.
        # No new skipped=>success exception is introduced for publication.
        delivery = original["jobs"]["deliver"]
        self.assertIn("browser-qualification", delivery["needs"])
        self.assertIn("browser-qualification", json.loads(delivery["with"]["qualifying-jobs"]))
        aggregate = original["jobs"]["browser-qualification"]
        self.assertIn("browser-compatibility", aggregate["needs"])
        self.assertEqual(aggregate["steps"][0]["env"]["BROWSER_RESULT"],
                         "${{ needs.browser-compatibility.result }}")
        self.assertEqual(aggregate["steps"][0]["run"], 'test "$BROWSER_RESULT" = success')
        self.assertNotIn("always()", delivery["if"])
        self.assertIn("github.event_name == 'push' || github.event_name == 'workflow_dispatch'", delivery["if"])

    def test_required_gate_rejects_missing_failed_or_skipped_browser_route(self):
        required = yaml.safe_load((ROOT / ".github/workflows/quality-gate.yml").read_text())
        gate = required["jobs"]["gate"]
        source = next(step["run"] for step in gate["steps"] if "RESULTS" in step.get("env", {}))
        script = source.split("python3 - <<'PY'\n", 1)[1].rsplit("\nPY", 1)[0]
        for result in ("success", "failure", "cancelled", "skipped", None):
            with self.subTest(browser_route=result):
                results = {name: {"result": "success"} for name in gate["needs"]}
                results["scope"]["outputs"] = {"run": "true", "reason": "required-path"}
                if result is None:
                    results.pop("check-0")
                else:
                    results["check-0"]["result"] = result
                executed = subprocess.run([sys.executable, "-c", script],
                    env={**os.environ, "RESULTS": json.dumps(results)}, capture_output=True, text=True)
                self.assertEqual(executed.returncode == 0, result == "success", executed.stderr)


class PlatformSurfaceTests(unittest.TestCase):
    """A diff that cannot reach the compiled payload skips only the legs that build it."""

    PAYLOAD_PATHS = ("shared-core/", "fuzz/", "ottplay-foss2/", "scripts/")
    GATED = ("portable", "browser-client", "browser-compatibility")

    def workflow(self, name):
        return yaml.safe_load((ROOT / ".github/workflows" / name).read_text())

    def surface(self, name):
        scope = self.workflow(name)["jobs"]["scope"]
        if "with" in scope:
            return json.loads(scope["with"]["platform-paths"])
        (classifier,) = [step for step in scope["steps"] if step.get("id") == "scope"]
        return json.loads(classifier["env"]["PLATFORM_PATHS"])

    def test_every_calling_workflow_declares_the_same_surface(self):
        delivery = self.surface("core.yml")
        for name in ("core-release-validation.yml", "quality-gate.yml"):
            with self.subTest(workflow=name):
                self.assertEqual(self.surface(name), delivery)
        scope = frozenset(delivery)
        for path in self.PAYLOAD_PATHS:
            self.assertIn(path, delivery)
            self.assertTrue(change_scope.in_surface(path + "anything", scope), path)
        self.assertTrue(change_scope.in_surface(".github/fuzz.json", scope))
        # A workflow or documentation edit is outside the surface by declaration.
        for path in (".github/workflows/core.yml", ".github/workflows/quality-gate.yml",
                     ".github/release-tests/test_core_distribution.py", "CONTRIBUTING.md"):
            self.assertFalse(change_scope.in_surface(path, scope), path)

    def test_classifier_keeps_the_payload_for_the_payload_and_drops_it_for_workflows(self):
        cases = {
            "shared-core/src/commonMain/kotlin/play/ott/core/GuideFeed.kt": (True, True),
            ".github/workflows/core.yml": (True, False),
            "CONTRIBUTING.md": (False, False),
        }
        for name, (run, platform) in cases.items():
            with self.subTest(changed=name):
                decision, verdict = self.classify(name)
                self.assertEqual(decision["run"], run)
                self.assertEqual(verdict["platform"], platform)

    def classify(self, changed):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for command in (("init", "-b", "main"), ("config", "user.name", "Scope Fixture"),
                            ("config", "user.email", "scope@example.invalid"),
                            ("config", "commit.gpgSign", "false")):
                subprocess.run(("git", *command), cwd=root, check=True, capture_output=True)
            base_files = ("shared-core/src/Main.kt", ".github/workflows/core.yml", "CONTRIBUTING.md")
            for name in base_files:
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("base\n")
            subprocess.run(("git", "add", "-A"), cwd=root, check=True, capture_output=True)
            subprocess.run(("git", "commit", "-m", "base"), cwd=root, check=True, capture_output=True)
            base = subprocess.run(("git", "rev-parse", "HEAD"), cwd=root, check=True,
                                  capture_output=True, text=True).stdout.strip()
            target = root / changed
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text((target.read_text() if target.exists() else "") + "changed\n")
            subprocess.run(("git", "add", "-A"), cwd=root, check=True, capture_output=True)
            subprocess.run(("git", "commit", "-m", "change"), cwd=root, check=True, capture_output=True)
            head = subprocess.run(("git", "rev-parse", "HEAD"), cwd=root, check=True,
                                  capture_output=True, text=True).stdout.strip()
            return change_scope.observe(
                root, "push", {"before": base, "after": head}, (), (),
                self.surface("core.yml"), False,
            )

    def test_only_the_compiled_legs_read_the_platform_verdict(self):
        for name in ("core.yml", "core-release-validation.yml"):
            jobs = self.workflow(name)["jobs"]
            for job in self.GATED:
                self.assertIn("needs.scope.outputs.platform != 'false'", jobs[job]["if"], f"{name}:{job}")
            # The cheap contract lane keeps running for a workflow edit.
            self.assertNotIn("platform", jobs["wire-contracts"]["if"], name)
        # Publication needs bytes this run actually built and qualified.
        self.assertEqual(self.workflow("core.yml")["jobs"]["deliver"]["if"].count(
            "needs.portable.result == 'success'"), 1)


if __name__ == "__main__":
    unittest.main()
