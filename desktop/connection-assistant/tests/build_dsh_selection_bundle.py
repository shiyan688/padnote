#!/usr/bin/env python3
"""Build a synthetic note.selection.v1 bundle for the standalone DSH E2E check."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
from pathlib import Path
import zipfile


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--png", type=Path, required=True)
    parser.add_argument("--note-id", required=True)
    parser.add_argument("--revision", type=int, required=True)
    parser.add_argument("--title", required=True)
    parser.add_argument("--instruction", required=True)
    args = parser.parse_args()

    png = args.png.read_bytes()
    png_sha = hashlib.sha256(png).hexdigest()
    canonical = f"input/selection.png\0{len(png)}\0{png_sha}\n"
    source = {
        "note_id": args.note_id,
        "note_revision": args.revision,
        "title": args.title,
        "entrypoint": "input/selection.png",
        "bundle_sha256": hashlib.sha256(canonical.encode("utf-8")).hexdigest(),
    }
    request = {
        "schema_version": "1.0",
        "task_type": "note.selection.v1",
        "task_id": "padnote-e2e-" + hashlib.sha256((args.note_id + str(args.revision)).encode()).hexdigest()[:24],
        "source": source,
        "brief": {"instruction": args.instruction, "preset_id": "selection_question"},
    }
    manifest = {
        "schema_version": "1.0",
        "files": [{
            "path": "input/selection.png",
            "media_type": "image/png",
            "size_bytes": len(png),
            "sha256": png_sha,
        }],
    }
    import io
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as output:
        output.writestr("request.json", json.dumps(request, ensure_ascii=False, separators=(",", ":")))
        output.writestr("input/manifest.json", json.dumps(manifest, ensure_ascii=False, separators=(",", ":")))
        output.writestr("input/content.md", b"")
        output.writestr("input/selection.png", png)
        output.writestr("work/.keep", b"")
        output.writestr("output/.keep", b"")
    raw = archive.getvalue()
    print(json.dumps({
        "bundle_base64": base64.b64encode(raw).decode("ascii"),
        "bundle_sha256": hashlib.sha256(raw).hexdigest(),
        "selection_sha256": png_sha,
    }, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
