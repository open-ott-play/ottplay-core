"""Lock runner routing and hosted-only provisioning without a YAML dependency.

GitHub syntax is independently checked by actionlint; these tests inspect the
small, deliberately explicit job/step blocks that control runner admission.
"""

import ast
import hashlib
import json
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TOOLKIT = "victron-venus/venus-os-ci-toolkit/.github/workflows/"
CORE = ".github/workflows/core.yml"
LOCK = ".github/ci-toolkit-workflows.lock.json"
GENERIC = "ottplay-k3s-linux-x64"
KVM = "ottplay-k3s-kvm-x64"
RELEASE = "ottplay-k3s-release-x64"
# This metadata-only gate uses the canonical opt-in public CI selector.
PUBLIC_CI_RUNNER = (
    "${{ fromJSON((vars.CI_RUNNER_MODE == 'self-hosted' || vars.CI_RUNNER_MODE == "
    "'k3s') && ((github.event_name == 'pull_request' && "
    'github.event.pull_request.head.repo.full_name == github.repository) || '
    '(contains(fromJSON(\'["push","schedule","workflow_dispatch"]\'), github.event_name) '
    "&& github.ref == format('refs/heads/{0}', "
    "github.event.repository.default_branch))) && (vars.CI_RUNNER_LABELS || '[]') || "
    '\'["ubuntu-latest"]\') }}'
)


def jobs(name):
    source = (ROOT / ".github/workflows" / name).read_text()
    body = source.split("\njobs:\n", 1)[1]
    return {match[0]: match[1] for match in re.findall(r"^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)", body, re.M | re.S)}


def steps(job):
    return re.findall(r"^      - (.*?)(?=^      - |\Z)", job, re.M | re.S)


def routed(label, hosted):
    return "${{ vars.CI_RUNNER_MODE == 'k3s' && github.ref == 'refs/heads/main' && (github.event_name == 'push' || github.event_name == 'workflow_dispatch' || github.event_name == 'schedule') && '" + label + "' || '" + hosted + "' }}"


def named_step(job, name):
    return next(step for step in steps(job) if step.startswith("name: " + name + "\n"))


def toolkit_revision(job, job_id, workflow, root=ROOT):
    """The toolkit revision this job runs: a remote call's pin or a locked bundle's.

    A remote call names its revision in the `uses:` line. A generated bundle
    names it in the file name, and the lock records the call that rendered it,
    the source path, the source revision and the content hash; all of them must
    agree with the file the runner would execute.
    """
    remote = re.findall(
        r"^    uses: " + re.escape(TOOLKIT + workflow + ".yml") + r"@([0-9a-f]{40})[ \t]*(?:#[^\n]*)?$",
        job,
        re.M,
    )
    bundle = re.findall(
        r"^    uses: \./\.github/workflows/toolkit-" + re.escape(workflow) + r"-([0-9a-f]{40})\.yml[ \t]*(?:#[^\n]*)?$",
        job,
        re.M,
    )
    if len(remote) + len(bundle) != 1:
        return None
    if remote:
        return remote[0]
    relative = ".github/workflows/toolkit-" + workflow + "-" + bundle[0] + ".yml"
    base = Path(root)
    try:
        locked = json.loads((base / LOCK).read_text())
        recorded = locked["files"][relative]
        call = locked["calls"][CORE][job_id]
    except (OSError, KeyError, ValueError):
        return None
    if call != TOOLKIT + workflow + ".yml@" + bundle[0]:
        return None
    if recorded.get("source_path") != ".github/workflows/" + workflow + ".yml":
        return None
    if recorded.get("source_sha") != bundle[0]:
        return None
    if hashlib.sha256((base / relative).read_bytes()).hexdigest() != recorded.get("sha256"):
        return None
    return bundle[0]


def delivery_revision(job, root=ROOT):
    """Read a matching pinned call and input, excluding comments and duplicates."""
    revision = toolkit_revision(job, "deliver", "vendor-update", root=root)
    inputs = re.findall(
        r"^      toolkit-revision: '([0-9a-f]{40})'[ \t]*(?:#[^\n]*)?$",
        job,
        re.M,
    )
    return revision if revision is not None and inputs == [revision] else None


class WorkflowRoutingTests(unittest.TestCase):
    def test_public_prs_and_nonmain_runs_stay_hosted_even_in_k3s_mode(self):
        for name in ['core.yml']:
            for job, source in jobs(name).items():
                if job == "browser-qualification":
                    # The gate's own condition still restricts execution to trusted main.
                    # Keep every canonical selector condition, role and fallback exact.
                    self.assertIn("runs-on: " + PUBLIC_CI_RUNNER + "\n", source)
                    continue
                match = re.search(r"(?:runs-on|runner): (\$\{\{ .*? \}\})", source)
                if not match:
                    continue
                expression = match[1][3:-2].strip()
                hosted = "ubuntu-latest" if name == "core.yml" or job == "scope" else "ubuntu-24.04"
                label = RELEASE if name == "release.yml" else KVM if job == "emulator" else GENERIC
                for mode in ("", "github", "k3s", "unexpected"):
                    for ref in ("refs/heads/main", "refs/heads/feature", "refs/pull/1/merge"):
                        for event in ("push", "workflow_dispatch", "schedule", "pull_request", "pull_request_target", "merge_group"):
                            code = expression.replace("vars.CI_RUNNER_MODE", repr(mode)).replace("github.ref", repr(ref)).replace("github.event_name", repr(event))
                            code = code.replace("&&", "and").replace("||", "or")
                            tree = ast.parse(code, mode="eval")
                            allowed = (ast.Expression, ast.BoolOp, ast.And, ast.Or, ast.Compare, ast.Eq, ast.Constant)
                            self.assertTrue(all(isinstance(node, allowed) for node in ast.walk(tree)))
                            result = eval(compile(tree, "<runner-expression>", "eval"), {"__builtins__": {}})
                            trusted = mode == "k3s" and ref == "refs/heads/main" and event in ("push", "workflow_dispatch", "schedule")
                            with self.subTest(workflow=name, job=job, mode=mode, ref=ref, event=event):
                                self.assertEqual(result, label if trusted else hosted)

    def test_current_artifact_qualification_and_signed_delivery_are_preserved(self):
        """Delivery must use the exact toolkit revision that qualified its payload."""
        workflow = jobs("core.yml")
        self.assertIn("artifact-id: ${{ steps.distribution.outputs.artifact-id }}", workflow["portable"])
        self.assertIn("artifact-digest: ${{ steps.distribution.outputs.artifact-digest }}", workflow["portable"])
        self.assertIn("- id: distribution", workflow["portable"])
        self.assertIn("needs: [scope, portable]", workflow["browser-client"])
        self.assertIn("artifact-ids: ${{ needs.portable.outputs.artifact-id }}", workflow["browser-client"])
        self.assertIn("distribute.cjs install-web", workflow["browser-client"])
        matrix = workflow["browser-compatibility"]
        self.assertIn("needs: [scope, portable]", matrix)
        self.assertIn("browser-artifact-id: ${{ needs.portable.outputs.artifact-id }}", matrix)
        self.assertIn("browser-artifact-path: shared-core/dist", matrix)
        self.assertIn("distribute.cjs install-web", matrix)
        self.assertIn("distribute.cjs check-web", matrix)
        self.assertIn("browser-test-command: node scripts/browser-acceptance.cjs", matrix)
        delivery = workflow["deliver"]
        self.assertIn("needs: [portable, browser-client, browser-qualification, wire-contracts]", delivery)
        updater = delivery_revision(delivery)
        self.assertIsNotNone(updater)
        self.assertIn("artifact-digest: ${{ needs.portable.outputs.artifact-digest }}", delivery)
        self.assertIn("      skip-receipt-only: true\n", delivery)
        self.assertNotIn("CI_RUNNER_MODE", delivery)
        self.assertNotIn("ottplay-k3s", delivery)

    def test_browser_delivery_gate_rejects_every_non_success_result(self):
        """Exercise the actual aggregate command, including skipped/cancelled runs."""
        workflow = jobs("core.yml")
        gate = workflow["browser-qualification"]
        self.assertIn("needs: [scope, browser-compatibility]", gate)
        self.assertIn("always()", gate)
        self.assertIn("github.ref == 'refs/heads/main'", gate)
        self.assertIn("github.event_name == 'push'", gate)
        self.assertIn("github.event_name == 'workflow_dispatch'", gate)
        self.assertIn("BROWSER_RESULT: ${{ needs.browser-compatibility.result }}", gate)
        condition = re.search(r"if: >-\n(.*?)\n    runs-on:", gate, re.S).group(1)
        condition = " ".join(condition.split())[3:-2].strip()
        for scope_run, reason in (("false", "documentation-only"), ("true", "source"), ("", ""), ("false", "unknown")):
            for platform in ("true", "false"):
                for event in ("push", "workflow_dispatch", "pull_request"):
                    expression = condition.replace("always()", "True").replace("&&", "and").replace("||", "or")
                    for name, value in {"github.ref": "refs/heads/main", "github.event_name": event,
                                        "needs.scope.outputs.run": scope_run,
                                        "needs.scope.outputs.reason": reason,
                                        "needs.scope.outputs.platform": platform}.items():
                        expression = expression.replace(name, repr(value))
                    selected = eval(expression, {"__builtins__": {}})
                    # The aggregate may only demand the matrix when a declared surface
                    # is reached and the diff is not proven documentation.
                    self.assertEqual(selected, event != "pull_request"
                                     and not (scope_run == "false" and reason == "documentation-only")
                                     and platform != "false")
        command = re.search(r"^        run: (.+)$", gate, re.M).group(1)
        for result in ("success", "failure", "skipped", "cancelled", "", "unknown"):
            with self.subTest(result=result):
                run = subprocess.run(["/bin/sh", "-c", command], env={"BROWSER_RESULT": result}, check=False)
                self.assertEqual(run.returncode == 0, result == "success")
        self.assertIn(
            "qualifying-jobs: '[\"portable\",\"browser-client\",\"browser-qualification\",\"wire-contracts\"]'",
            workflow["deliver"],
        )

    def test_comments_cannot_supply_a_delivery_revision(self):
        """An obsolete SHA in a comment must not qualify an unpinned call."""
        sha = "a" * 40
        prefix = "    uses: victron-venus/venus-os-ci-toolkit/.github/workflows/vendor-update.yml@"
        call = prefix + sha + "\n"
        revision = "      toolkit-revision: '" + sha + "'\n"
        pinned = call + revision
        self.assertEqual(delivery_revision(pinned), sha)
        self.assertIsNone(delivery_revision("    # " + pinned.strip() + "\n"))
        self.assertIsNone(delivery_revision(prefix + "main\n    # " + pinned.strip() + "\n"))
        self.assertIsNone(delivery_revision(pinned + pinned))
        mismatched = "      toolkit-revision: '" + "b" * 40 + "'\n"
        self.assertIsNone(delivery_revision(call + mismatched + "      # " + revision.strip() + "\n"))

    def test_a_vendored_delivery_resolves_through_the_lock(self):
        """A generated delivery call counts only as the recorded render of its revision."""
        sha = "a" * 40
        bundle = ".github/workflows/toolkit-vendor-update-" + sha + ".yml"
        call = "    uses: ./" + bundle + "                         # main\n"
        revision = "      toolkit-revision: '" + sha + "'\n"

        def delivery(recorded=None, content=b"vendored delivery\n", inputs=revision):
            directory = tempfile.TemporaryDirectory()
            self.addCleanup(directory.cleanup)
            root = Path(directory.name)
            (root / bundle).parent.mkdir(parents=True)
            (root / bundle).write_bytes(content)
            (root / LOCK).write_text(json.dumps({
                "calls": {CORE: {"deliver": TOOLKIT + "vendor-update.yml@" + (recorded or sha)}},
                "files": {bundle: {
                    "sha256": hashlib.sha256(b"vendored delivery\n").hexdigest(),
                    "source_path": ".github/workflows/vendor-update.yml",
                    "source_sha": sha,
                }},
            }))
            return delivery_revision(call + inputs, root=root)

        self.assertEqual(delivery(), sha)
        self.assertIsNone(delivery(recorded="b" * 40))
        self.assertIsNone(delivery(content=b"hand edited\n"))
        self.assertIsNone(delivery(inputs="      toolkit-revision: '" + "b" * 40 + "'\n"))
        self.assertIsNone(delivery(inputs=revision + revision))

    def test_scope_and_all_linux_jobs_route_directly_without_hosted_bootstrap(self):
        workflow = jobs("core.yml")
        self.assertEqual(set(workflow), {"scope", "portable", "browser-client", "browser-compatibility", "browser-qualification", "wire-contracts", "deliver"})
        self.assertIn("runner: " + routed(GENERIC, "ubuntu-latest"), workflow["scope"])
        self.assertIsNotNone(toolkit_revision(workflow["scope"], "scope", "change-scope"))
        for name in ("portable", "browser-client", "wire-contracts"):
            job = workflow[name]
            self.assertIn("runs-on: " + routed(GENERIC, "ubuntu-latest"), job)
            self.assertRegex(job, r"needs: (?:scope|\[scope, portable\])")
            self.assertIn("needs.scope.outputs.reason != 'documentation-only'", job)
            hardened = steps(job)
            self.assertRegex(hardened[0], r"(?m)^        uses: step-security/harden-runner@[0-9a-f]{40}(?:[ \t]+#[^\n]*)?$")
            self.assertIn("egress-policy: audit", hardened[0])
            sequence = hardened[1:]
            self.assertTrue(sequence[0].startswith("uses: actions/checkout@"))
            self.assertIn("ci-runner-preflight.py", sequence[1])
            self.assertIn("if: runner.environment == 'self-hosted'", sequence[1])
            self.assertIn("working-directory: ${{ github.workspace }}", sequence[1])

    def test_selfhost_browser_never_installs_system_packages(self):
        browser = jobs("core.yml")["browser-client"]
        self.assertIn("ci-runner-preflight.py browser", browser)
        system_steps = [step for step in steps(browser) if "sudo " in step or "--with-deps" in step]
        self.assertEqual(len(system_steps), 3)
        for step in system_steps:
            self.assertIn("if: runner.environment == 'github-hosted'", step)
        prepared = named_step(browser, "Install Chromium on the prepared self-hosted image")
        self.assertIn("if: runner.environment == 'self-hosted'", prepared)
        self.assertIn("run: npx playwright install chromium\n", prepared)
        self.assertNotIn("--with-deps", prepared)
        fixture = named_step(browser, "Generate synthetic playback fixture")
        self.assertIn("ffmpeg -nostdin", fixture)
        self.assertNotIn("sudo", fixture)
        for suite in ("test:provider-browser", "test:epg-browser", "test:compat-browser"):
            self.assertIn(suite, browser)

    def test_manual_smoke_is_independent_of_mode_and_runs_real_chromium(self):
        source = (ROOT / ".github/workflows/runner-smoke.yml").read_text()
        workflow = jobs("runner-smoke.yml")
        self.assertEqual(set(workflow), {"smoke-linux"})
        self.assertIn("  workflow_dispatch:\n", source)
        self.assertNotRegex(source, r"(?m)^  (push|pull_request|schedule):")
        self.assertNotIn("CI_RUNNER_MODE", source)
        self.assertNotIn("secrets.", source)
        job = workflow["smoke-linux"]
        self.assertIn("runs-on: " + GENERIC + "\n", job)
        self.assertIn("if: github.ref == 'refs/heads/main'", job)
        self.assertIn("persist-credentials: false", job)
        self.assertIn("ci-runner-preflight.py browser", job)
        self.assertIn("chromium.launch", job)
        self.assertIn("run: /opt/ottplay/smoke.sh linux", job)
        self.assertLess(job.index("actions/setup-go@"), job.index("/opt/ottplay/smoke.sh"))
        self.assertNotIn("--with-deps", job)
        self.assertNotIn("sudo", job)


if __name__ == "__main__":
    unittest.main()
