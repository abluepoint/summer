#!/usr/bin/env python3
"""Package summer-connect using the repository's runtime helpers."""

from pathlib import Path
import argparse
from zipfile import ZIP_DEFLATED, ZipFile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    helpers = Path(__file__).resolve().parent
    skill = helpers.parents[1] / "skills" / "summer-connect"

    with ZipFile(args.output, "x", ZIP_DEFLATED) as archive:
        archive.write(skill / "SKILL.md", "summer-connect/SKILL.md")
        for name in ("connect.py", "execute.py", "rathole_bridge.py", "turn_images.py"):
            archive.write(helpers / name, f"summer-connect/scripts/{name}")


if __name__ == "__main__":
    main()
