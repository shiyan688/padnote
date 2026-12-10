"""Place the verified Windows runtime inside a locally checked-out DSH plugin."""
import argparse
from pathlib import Path
import shutil


def stage_plugin(stage: Path, plugin: Path) -> None:
    target = plugin / "integrations/padnote/bridge-win32-x64"
    target.mkdir(parents=True, exist_ok=False)
    ignore = shutil.ignore_patterns("__pycache__", "*.pyc")
    for name in ("runtime", "licenses", "padnote_assistant", "vendor"):
        shutil.copytree(stage / name, target / name, ignore=ignore)
    for name in ("THIRD_PARTY_NOTICES.md", "PROJECT_LICENSE.md", "PROJECT_LICENSING.md",
                 "PROJECT_THIRD_PARTY_NOTICES.md", "requirements-win.lock"):
        shutil.copy2(stage / name, target / name)
    shutil.copy2(Path(__file__).resolve().parents[1] / "dsh_plugin_host.py", target)


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("stage", type=Path)
    cli.add_argument("plugin", type=Path)
    args = cli.parse_args()
    stage_plugin(args.stage, args.plugin)
