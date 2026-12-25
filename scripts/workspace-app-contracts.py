"""Distribute canonical app contract outputs to resolved consumer checkouts."""

import argparse
import hashlib
import importlib.util
import json
import subprocess

from checkouts import verify_checkout
from consumer_paths import SOURCE_ROOT, checkout_pins, consumer_path

TARGETS = {
    "foss": "ottplay-foss",
    "control": "ottplay-control-server",
    "lg": "ottplay-lg",
}


def canonical_generator(source_root):
    script = source_root / "scripts/generate-app-contracts.py"
    spec = importlib.util.spec_from_file_location("ottplay_app_contracts", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def distribute(*, check=False, selected=None, source_root=SOURCE_ROOT, environ=None):
    generator = canonical_generator(source_root)
    contracts = generator.load_contracts()
    script = (source_root / "scripts/generate-app-contracts.py").read_bytes()
    script_digest = hashlib.sha256(script).hexdigest()
    pins = checkout_pins(source_root)
    targets = [selected] if selected else list(TARGETS)
    bases = {}
    for target in targets:
        name = TARGETS[target]
        base = consumer_path(name, source_root, environ)
        # Distribution intentionally permits development branches/local changes,
        # but cannot create or write into an unrelated/missing repository.
        verify_checkout(base, pins[name], revision=False, clean=False)
        bases[target] = base
    pending = []
    for target in targets:
        files = {
            rel: value for rel, value in generator.outputs(target, contracts).items()
        }
        files["scripts/generate-app-contracts.py"] = script
        receipt = generator.make_receipt(contracts, target, script_digest)
        files["contracts/app-source.json"] = (
            json.dumps(receipt, indent=2) + "\n"
        ).encode()
        pending.extend((bases[target] / rel, value) for rel, value in files.items())
    # Refuse symlinked output paths before writing any generated files.
    for dest, _ in pending:
        if any(path.is_symlink() for path in (dest, *dest.parents)):
            raise ValueError(f"App contract output path contains a symlink: {dest}")
    bad = []
    for dest, value in pending:
        if check:
            if not dest.is_file() or dest.read_bytes() != value:
                bad.append(str(dest))
        else:
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(value)
    if bad:
        raise ValueError("Generated app contracts differ:\n" + "\n".join(bad))
    print(
        ("Checked" if check else "Generated") + f" app contracts ({', '.join(targets)})"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--target", choices=list(TARGETS))
    args = parser.parse_args()
    try:
        distribute(check=args.check, selected=args.target)
    except (ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
