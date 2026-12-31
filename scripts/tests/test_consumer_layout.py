"""Exercise path selection and checkout safety using disposable local repositories."""

import contextlib
import hashlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import checkouts
import consumer_paths

spec = importlib.util.spec_from_file_location(
    "workspace_wire", SCRIPTS / "workspace-wire.py"
)
wire = importlib.util.module_from_spec(spec)
spec.loader.exec_module(wire)

app_spec = importlib.util.spec_from_file_location(
    "workspace_app_contracts", SCRIPTS / "workspace-app-contracts.py"
)
app_contracts = importlib.util.module_from_spec(app_spec)
app_spec.loader.exec_module(app_contracts)


def git(directory, *args):
    return subprocess.check_output(
        ["git", "-C", str(directory), *args], text=True, stderr=subprocess.PIPE
    ).strip()


def initialize(directory, origin):
    directory.mkdir(parents=True)
    git(directory, "init", "-q")
    git(directory, "config", "user.name", "Layout fixture")
    git(directory, "config", "user.email", "layout@example.invalid")
    git(directory, "remote", "add", "origin", origin)
    (directory / "fixture.txt").write_text("original\n")
    git(directory, "add", "fixture.txt")
    git(
        directory,
        "-c",
        "commit.gpgsign=false",
        "-c",
        "core.hooksPath=/dev/null",
        "commit",
        "-qm",
        "fixture",
    )
    return git(directory, "rev-parse", "HEAD")


class Fixture(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        self.source = self.root / "ottplay-core"
        self.source.mkdir()
        self.pins = consumer_paths.checkout_pins()
        self.save_pins()

    def save_pins(self):
        (self.source / "checkouts.json").write_text(json.dumps(self.pins))

    def checkout(self, name="ottplay-foss", base=None):
        target = (base or self.root) / name
        self.pins[name]["revision"] = initialize(target, self.pins[name]["url"])
        self.save_pins()
        return target


class LayoutTests(Fixture):
    def test_default_siblings_ignore_source_folder_name(self):
        for folder in ("ottplay-core", "renamed-source"):
            source = self.root / folder
            source.mkdir(exist_ok=True)
            (source / "checkouts.json").write_text(json.dumps(self.pins))
            self.assertEqual(
                consumer_paths.consumer_path("ottplay-foss", source, {}),
                self.root / "ottplay-foss",
            )
            self.assertEqual(
                consumer_paths.workspace_path("ottplay-foss2/src/app.js", source, {}),
                source / "ottplay-foss2/src/app.js",
            )

    def test_explicit_isolated_root_and_historical_paths(self):
        isolated = self.root / "ci consumers"
        env = {"OTTPLAY_CONSUMER_ROOT": str(isolated)}
        self.assertEqual(
            consumer_paths.consumer_path("ottplay-android", self.source, env),
            isolated / "ottplay-android",
        )
        self.assertEqual(
            consumer_paths.workspace_path(
                "ottplay-foss/tests/fixture.json", self.source, env
            ),
            isolated / "ottplay-foss/tests/fixture.json",
        )
        self.assertEqual(
            consumer_paths.workspace_path(
                "shared-core/dist/receipt.json", self.source, env
            ),
            self.source / "shared-core/dist/receipt.json",
        )
        self.assertEqual(
            consumer_paths.workspace_path("reports/result.json", self.source, env),
            self.source / "reports/result.json",
        )

    def test_bad_root_and_escaping_names_are_rejected(self):
        for value in ("", "relative/path"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                consumer_paths.consumer_root(
                    self.source, {"OTTPLAY_CONSUMER_ROOT": value}
                )
        for name in ("unknown", "../ottplay-foss", "ottplay-foss/../outside"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                consumer_paths.consumer_path(name, self.source, {})
        for name in ("/absolute", "../outside", "ottplay-foss/../outside"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                consumer_paths.workspace_path(name, self.source, {})

    def test_cli_uses_same_resolution_from_an_unrelated_cwd(self):
        env = dict(os.environ, OTTPLAY_CONSUMER_ROOT=str(self.root / "isolated"))
        result = subprocess.check_output(
            [sys.executable, str(SCRIPTS / "consumer_paths.py")],
            cwd=self.root,
            env=env,
            text=True,
        )
        self.assertEqual(json.loads(result), consumer_paths.layout(environ=env))


class CheckoutTests(Fixture):
    def test_matching_checkout_unchanged_with_equivalent_ssh_origin(self):
        target = self.checkout()
        git(
            target,
            "remote",
            "set-url",
            "origin",
            "git@github.com:open-ott-play/ottplay-foss.git",
        )
        before = (git(target, "rev-parse", "HEAD"), git(target, "symbolic-ref", "HEAD"))
        with (
            contextlib.redirect_stdout(io.StringIO()),
            patch.object(checkouts.subprocess, "run", wraps=subprocess.run) as commands,
        ):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        for call in commands.call_args_list:
            self.assertNotIn("clone", call.args[0])
            self.assertNotIn("checkout", call.args[0])
        self.assertEqual(
            before,
            (git(target, "rev-parse", "HEAD"), git(target, "symbolic-ref", "HEAD")),
        )

    def test_wrong_revision_is_not_reset(self):
        target = self.checkout()
        expected = self.pins["ottplay-foss"]["revision"]
        (target / "fixture.txt").write_text("newer work\n")
        git(target, "add", "fixture.txt")
        git(
            target,
            "-c",
            "commit.gpgsign=false",
            "-c",
            "core.hooksPath=/dev/null",
            "commit",
            "-qm",
            "newer",
        )
        before = git(target, "rev-parse", "HEAD")
        self.assertNotEqual(before, expected)
        with self.assertRaisesRegex(ValueError, "differs from pin"):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        self.assertEqual(git(target, "rev-parse", "HEAD"), before)
        self.assertEqual((target / "fixture.txt").read_text(), "newer work\n")

    def test_wrong_origin_same_commit_rejected(self):
        target = self.checkout()
        git(
            target,
            "remote",
            "set-url",
            "origin",
            "https://github.com/unrelated/project.git",
        )
        with self.assertRaisesRegex(ValueError, "origin differs"):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        self.assertEqual(
            git(target, "config", "remote.origin.url"),
            "https://github.com/unrelated/project.git",
        )

    def test_parent_repository_is_not_mistaken_for_consumer(self):
        parent = self.root / "parent-repo"
        self.pins["ottplay-foss"]["revision"] = initialize(
            parent, self.pins["ottplay-foss"]["url"]
        )
        self.save_pins()
        (parent / "ottplay-foss").mkdir()
        with self.assertRaisesRegex(ValueError, "not the root"):
            checkouts.materialize(
                ["ottplay-foss"], self.source, {"OTTPLAY_CONSUMER_ROOT": str(parent)}
            )

    def test_tracked_and_untracked_changes_are_preserved(self):
        target = self.checkout()
        for file in ("fixture.txt", "untracked.txt"):
            with self.subTest(file=file):
                path = target / file
                original = path.read_bytes() if path.exists() else None
                path.write_text("local work\n")
                with self.assertRaisesRegex(ValueError, "local changes"):
                    checkouts.materialize(["ottplay-foss"], self.source, {})
                self.assertEqual(path.read_text(), "local work\n")
                if original is None:
                    path.unlink()
                else:
                    path.write_bytes(original)

    def test_symlink_and_non_repository_are_rejected(self):
        other = self.root / "elsewhere"
        other.mkdir()
        target = self.root / "ottplay-foss"
        target.symlink_to(other, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "not a symlink"):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        target.unlink()
        target.mkdir()
        with self.assertRaisesRegex(ValueError, "cannot verify Git"):
            checkouts.materialize(["ottplay-foss"], self.source, {})

    def test_all_existing_targets_checked_before_any_clone(self):
        target = self.checkout("ottplay-swop")
        git(target, "remote", "set-url", "origin", "https://example.invalid/wrong.git")
        with (
            patch.object(checkouts.subprocess, "run", wraps=subprocess.run) as commands,
            self.assertRaisesRegex(ValueError, "origin differs"),
        ):
            checkouts.materialize(["ottplay-foss", "ottplay-swop"], self.source, {})
        for call in commands.call_args_list:
            self.assertNotIn("clone", call.args[0])
            self.assertNotIn("checkout", call.args[0])
        self.assertFalse((self.root / "ottplay-foss").exists())

    def test_missing_checkout_clones_only_into_explicit_root(self):
        seed = self.root / "seed"
        revision = initialize(seed, "https://example.invalid/fixture.git")
        self.pins["ottplay-foss"] = {"url": str(seed), "revision": revision}
        self.save_pins()
        isolated = self.root / "isolated"
        with contextlib.redirect_stdout(io.StringIO()):
            checkouts.materialize(
                ["ottplay-foss"], self.source, {"OTTPLAY_CONSUMER_ROOT": str(isolated)}
            )
        self.assertEqual(git(isolated / "ottplay-foss", "rev-parse", "HEAD"), revision)
        self.assertEqual(git(isolated / "ottplay-foss", "status", "--porcelain"), "")
        self.assertFalse((self.root / "ottplay-foss").exists())
        self.assertFalse((self.source / "ottplay-foss").exists())

    def test_missing_checkout_fetches_pin_outside_cloned_branches(self):
        seed = self.root / "seed"
        original = initialize(seed, "https://example.invalid/fixture.git")
        (seed / "fixture.txt").write_text("pinned pull request\n")
        git(seed, "add", "fixture.txt")
        git(
            seed, "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null",
            "commit", "-qm", "pull request",
        )
        revision = git(seed, "rev-parse", "HEAD")
        git(seed, "update-ref", "refs/pull/1/head", revision)
        git(seed, "reset", "--hard", original)
        # file:// uses the upload protocol instead of copying local objects,
        # so the PR-only commit is absent from a normal branch/tag clone.
        url = seed.as_uri()
        probe = self.root / "ordinary-clone"
        subprocess.run(
            ["git", "clone", "--no-checkout", url, str(probe)],
            check=True, capture_output=True,
        )
        with self.assertRaises(subprocess.CalledProcessError):
            git(probe, "cat-file", "-e", f"{revision}^{{commit}}")
        self.pins["ottplay-foss"] = {"url": url, "revision": revision}
        self.save_pins()
        with contextlib.redirect_stdout(io.StringIO()):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        target = self.root / "ottplay-foss"
        self.assertEqual(git(target, "rev-parse", "HEAD"), revision)
        self.assertEqual((target / "fixture.txt").read_text(), "pinned pull request\n")
        self.assertEqual(git(target, "status", "--porcelain"), "")

    def test_missing_checkout_rejects_unavailable_pin(self):
        seed = self.root / "seed"
        initialize(seed, "https://example.invalid/fixture.git")
        self.pins["ottplay-foss"] = {"url": seed.as_uri(), "revision": "f" * 40}
        self.save_pins()
        with self.assertRaises(subprocess.CalledProcessError):
            checkouts.materialize(["ottplay-foss"], self.source, {})
        target = self.root / "ottplay-foss"
        self.assertFalse((target / "fixture.txt").exists())
        # A failed preparation must not silently accept origin's default head.
        with self.assertRaisesRegex(ValueError, "differs from pin"):
            checkouts.materialize(["ottplay-foss"], self.source, {})


class WireTests(Fixture):
    def setUp(self):
        super().setUp()
        for relative in (
            "scripts/generate-wire-contracts.py",
            "contracts/ottplay-wire-v1.json",
        ):
            dest = self.source / relative
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(SCRIPTS.parent / relative, dest)

    def distribute(self, **kwargs):
        with contextlib.redirect_stdout(io.StringIO()):
            wire.distribute(source_root=self.source, environ={}, **kwargs)

    def test_default_distribution_retains_generator_and_standalone_receipt(self):
        for name in wire.TARGETS.values():
            self.checkout(name)
        canonical = (self.source / "scripts/generate-wire-contracts.py").read_bytes()
        self.distribute()
        self.distribute(check=True)
        for target, name in wire.TARGETS.items():
            base = self.root / name
            self.assertEqual(
                (base / "scripts/generate-wire-contracts.py").read_bytes(), canonical
            )
            receipt = json.loads((base / "contracts/wire-source.json").read_text())
            self.assertEqual(receipt["target"], target)
            self.assertEqual(
                receipt["generatorSha256"], hashlib.sha256(canonical).hexdigest()
            )
            result = subprocess.run(
                [
                    sys.executable,
                    str(base / "scripts/generate-wire-contracts.py"),
                    "--check",
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertFalse((self.source / name).exists())
        self.assertEqual(
            (self.source / "scripts/generate-wire-contracts.py").read_bytes(), canonical
        )

    def test_explicit_root_and_selected_target_do_not_touch_siblings(self):
        default = self.checkout()
        isolated = self.root / "isolated"
        target = self.checkout(base=isolated)
        with contextlib.redirect_stdout(io.StringIO()):
            wire.distribute(
                selected="main",
                source_root=self.source,
                environ={"OTTPLAY_CONSUMER_ROOT": str(isolated)},
            )
        self.assertTrue((target / "src/shared/wire-contracts.ts").is_file())
        self.assertFalse((default / "src").exists())

    def test_check_detects_drift_without_repair(self):
        target = self.checkout()
        self.distribute(selected="main")
        file = target / "src/shared/wire-contracts.ts"
        file.write_text("changed\n")
        with self.assertRaisesRegex(ValueError, "Generated wire contracts differ"):
            self.distribute(check=True, selected="main")
        self.assertEqual(file.read_text(), "changed\n")

    def test_missing_wrong_repo_and_symlink_output_fail_before_write(self):
        with self.assertRaisesRegex(ValueError, "existing repository"):
            self.distribute(selected="main")
        target = self.checkout()
        git(target, "remote", "set-url", "origin", "https://example.invalid/wrong.git")
        with self.assertRaisesRegex(ValueError, "origin differs"):
            self.distribute(selected="main")
        self.assertFalse((target / "src").exists())
        git(target, "remote", "set-url", "origin", self.pins["ottplay-foss"]["url"])
        outside = self.root / "outside"
        outside.mkdir()
        (target / "src").symlink_to(outside, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "symlink"):
            self.distribute(selected="main")
        self.assertEqual(list(outside.iterdir()), [])
        self.assertFalse((target / "contracts").exists())


class AppContractTests(Fixture):
    def setUp(self):
        super().setUp()
        for relative in (
            "scripts/generate-app-contracts.py",
            "contracts/app",
        ):
            source = SCRIPTS.parent / relative
            dest = self.source / relative
            if source.is_dir():
                shutil.copytree(source, dest)
            else:
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, dest)

    def distribute(self, **kwargs):
        with contextlib.redirect_stdout(io.StringIO()):
            app_contracts.distribute(source_root=self.source, environ={}, **kwargs)

    def test_default_distribution_is_deterministic_and_self_checking(self):
        for name in app_contracts.TARGETS.values():
            self.checkout(name)
        canonical = (self.source / "scripts/generate-app-contracts.py").read_bytes()
        self.distribute()
        first = {
            path.relative_to(self.root): path.read_bytes()
            for path in self.root.rglob("*")
            if path.is_file() and ".git" not in path.parts
        }
        self.distribute()
        second = {
            path.relative_to(self.root): path.read_bytes()
            for path in self.root.rglob("*")
            if path.is_file() and ".git" not in path.parts
        }
        self.assertEqual(first, second)
        self.distribute(check=True)
        for target, name in app_contracts.TARGETS.items():
            base = self.root / name
            self.assertEqual(
                (base / "scripts/generate-app-contracts.py").read_bytes(), canonical
            )
            receipt = json.loads((base / "contracts/app-source.json").read_text())
            self.assertEqual(receipt["target"], target)
            self.assertEqual(
                receipt["generatorSha256"], hashlib.sha256(canonical).hexdigest()
            )
            result = subprocess.run(
                [
                    sys.executable,
                    str(base / "scripts/generate-app-contracts.py"),
                    "--check",
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertFalse((self.source / name).exists())

    def test_explicit_root_and_selected_target_do_not_touch_siblings(self):
        default = self.checkout()
        isolated = self.root / "isolated"
        target = self.checkout(base=isolated)
        with contextlib.redirect_stdout(io.StringIO()):
            app_contracts.distribute(
                selected="foss",
                source_root=self.source,
                environ={"OTTPLAY_CONSUMER_ROOT": str(isolated)},
            )
        self.assertTrue((target / "contracts/favorites-v1.json").is_file())
        self.assertFalse((default / "contracts/app").exists())

    def test_check_detects_drift_without_repair(self):
        target = self.checkout()
        self.distribute(selected="foss")
        file = target / "contracts/favorites-v1.json"
        file.write_text("changed\n")
        with self.assertRaisesRegex(ValueError, "Generated app contracts differ"):
            self.distribute(check=True, selected="foss")
        self.assertEqual(file.read_text(), "changed\n")
        result = subprocess.run(
            [
                sys.executable,
                str(target / "scripts/generate-app-contracts.py"),
                "--check",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)

    def test_shared_core_contracts_are_ascii_canonical_and_distributed(self):
        canonical_dir = self.source / "contracts/app"
        distribution = app_contracts.canonical_generator(self.source).DISTRIBUTION
        for name in ("aggregate-catalog-v1.json", "modern-presentation-v1.json"):
            raw = (canonical_dir / name).read_bytes()
            self.assertTrue(raw.isascii(), name)
            self.assertEqual(
                raw,
                (json.dumps(json.loads(raw), indent=2, ensure_ascii=False) + "\n").encode(),
                name,
            )
            self.assertIn(name, distribution)
            self.assertEqual(sorted(distribution[name]), ["control", "foss", "lg"])

    def test_aggregate_and_modern_contract_examples_match_shared_shape(self):
        canonical_dir = SCRIPTS.parent / "contracts/app"
        aggregate = json.loads((canonical_dir / "aggregate-catalog-v1.json").read_text())
        modern = json.loads((canonical_dir / "modern-presentation-v1.json").read_text())
        self.assertEqual(aggregate["version"], 1)
        self.assertEqual(aggregate["item_kinds"], ["live", "media"])
        self.assertEqual(aggregate["all_provider"]["id"], "system:all")
        self.assertEqual(aggregate["favorites"]["default_limit"], 100)
        for field in aggregate["aggregate_catalog"]["item_fields"]:
            self.assertIn(field, aggregate["examples"]["item"])
        self.assertEqual(
            aggregate["examples"]["resolution"]["playbackTarget"],
            {"sourceId": "m3u", "channelId": "1", "kind": "live"},
        )
        self.assertEqual(
            aggregate["examples"]["favorite_entry"]["playbackTarget"]["kind"], "vod"
        )
        self.assertEqual(modern["version"], 1)
        self.assertEqual(modern["default_mode"], "classic")
        self.assertEqual(modern["card_kinds"], ["media", "live", "folder"])
        live = modern["card_anatomy"]["live"]
        media = modern["card_anatomy"]["media"]
        folder = modern["card_anatomy"]["folder"]
        for key in (
            "landscape",
            "title_lines",
            "meta_lines",
            "focus_ring_px",
            "progress_height",
        ):
            self.assertEqual(media[key], live[key], key)
        self.assertEqual(
            (media["art_fit"], live["art_fit"], folder["art_fit"]),
            ("cover", "contain", "contain"),
        )
        self.assertTrue(live["has_programme_line"])
        self.assertFalse(folder["landscape"])
        self.assertEqual(modern["examples"]["card_anatomy_live"]["kind"], "live")
        for state in modern["folder_state_mapping"].values():
            self.assertIn(state, modern["folder_states"])

    def test_shared_core_contracts_distribute_to_each_target(self):
        for name in app_contracts.TARGETS.values():
            self.checkout(name)
        self.distribute()
        for target, repo in app_contracts.TARGETS.items():
            base = self.root / repo
            for contract in (
                "aggregate-catalog-v1.json",
                "modern-presentation-v1.json",
            ):
                canonical = (self.source / "contracts/app" / contract).read_bytes()
                self.assertEqual((base / "contracts" / contract).read_bytes(), canonical)
                self.assertEqual(
                    (base / "contracts/app" / contract).read_bytes(), canonical
                )
            receipt = json.loads((base / "contracts/app-source.json").read_text())
            self.assertIn("aggregate-catalog-v1.json", receipt["contracts"])
            self.assertIn("modern-presentation-v1.json", receipt["contracts"])

    def test_missing_wrong_repo_and_symlink_output_fail_before_write(self):
        with self.assertRaisesRegex(ValueError, "existing repository"):
            self.distribute(selected="foss")
        target = self.checkout()
        git(target, "remote", "set-url", "origin", "https://example.invalid/wrong.git")
        with self.assertRaisesRegex(ValueError, "origin differs"):
            self.distribute(selected="foss")
        self.assertFalse((target / "contracts/app").exists())
        git(target, "remote", "set-url", "origin", self.pins["ottplay-foss"]["url"])
        outside = self.root / "outside"
        outside.mkdir()
        (target / "contracts").symlink_to(outside, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "symlink"):
            self.distribute(selected="foss")
        self.assertEqual(list(outside.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
