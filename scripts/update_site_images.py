#!/usr/bin/env python3
"""Refresh the website's screenshots and icons from the mod.

Screenshots come from the client game tests (./gradlew runClientGameTest), which save them as
build/run/clientGameTest/screenshots/NNNN_<name>.png. Each site image lists the test screenshots
it can use, best first, so a sharper 1080p capture wins when the run made one. Crops are fractions
of the frame, so they fit 1280x720 and 1920x1080 captures alike. Images are never upscaled.

    python3 scripts/update_site_images.py [screenshot folder]

For the staged cabin scenes, run ./gradlew runClientGameTest -PgameTests=site
then python3 scripts/update_site_images.py --lake before running another suite.

Needs Pillow with WebP support.
"""

import argparse
import shutil
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SITE = ROOT / "site" / "assets"
SPRITES = ROOT / "src/main/resources/assets/pocket/textures/gui/sprites/map"

FULL = None

# Output name: (test screenshots, best first; crop as left, top, right, bottom fractions; max width)
IMAGES = {
    "waypoint-chat.webp": (["chat-shared-waypoint"], (0.0, 0.758, 0.791, 0.835), 1600),
    "exposure.webp": (
        ["site-pocket-exposure-rays", "pocket-exposure-rays"],
        (0.344, 0.247, 0.672, 0.575),
        1600,
    ),
    "settings.webp": (["pocket-settings-item"], FULL, 1600),
    "scans.webp": (
        ["pocket-saved-scans-overview-1080p-gui3", "pocket-saved-scans-overview"],
        FULL,
        1600,
    ),
    "blocks.webp": (
        ["block-encyclopedia-wide-1080p-gui3", "block-encyclopedia-wide"],
        FULL,
        1600,
    ),
    "entities.webp": (["entity-encyclopedia-1080p-gui3", "entity-encyclopedia"], FULL, 1600),
    "drops.webp": (["loot-drops"], FULL, 1600),
    "give.webp": (
        ["give-summon-item-options-1080p-gui3", "give-summon-item-options"],
        FULL,
        1600,
    ),
    "summon.webp": (["give-summon-entities-1080p-gui3", "give-summon-entities"], FULL, 1600),
    "command-editor.webp": (
        ["command-editor-give-1080p-gui3", "command-editor-give"],
        FULL,
        1600,
    ),
    "command-block.webp": (
        ["command-block-absolute-1080p-gui3", "command-block-absolute"],
        (0.219, 0.019, 0.875, 0.685),
        1600,
    ),
}


# Keep test notifications and unrelated fixtures out of the tour, even on a full refresh.
LAKE = {
    "map-2d.webp": (["lake-flat"], FULL, 1600),
    "map-menu.webp": (["lake-menu"], FULL, 1600),
    "map-selection.webp": (["lake-selection"], FULL, 1600),
    "map-heatmap.webp": (["lake-heat"], FULL, 1600),
    "waypoint-world.webp": (["lake-pin"], (0.15, 0, 0.85, 0.70), 1600),
    "hitboxes.webp": (["lake-lantern"], FULL, 1600),
    "ranges.webp": (["lake-range"], FULL, 1600),
    "lake-scan.webp": (["lake-scan"], FULL, 1600),
    "og.jpg": (["lake-range"], FULL, 1200),
    **{f"orbit-{i}.webp": ([f"lake-orbit-{i}"], FULL, 1600) for i in range(4)},
}


def find(folder, names):
    """The newest screenshot for the first name that has one."""
    for name in names:
        matches = sorted(folder.glob(f"[0-9][0-9][0-9][0-9]_{name}.png"))
        if matches:
            return matches[-1]
    return None


def render(source, crop, max_width, target):
    with Image.open(source) as image:
        image = image.convert("RGB")
        if crop:
            w, h = image.size
            image = image.crop(tuple(round(f * s) for f, s in zip(crop, (w, h, w, h))))
        if image.width > max_width:
            height = round(image.height * max_width / image.width)
            image = image.resize((max_width, height), Image.Resampling.LANCZOS)
        if target.suffix == ".jpg":
            image.save(target, "JPEG", quality=86, optimize=True, progressive=True)
        else:
            image.save(target, "WEBP", quality=90 if target.name in LAKE else 84, method=6)
        return image.size


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lake", action="store_true", help="Refresh only the staged site scenes")
    parser.add_argument("folder", nargs="?", type=Path, default=ROOT / "build/run/clientGameTest/screenshots")
    args = parser.parse_args()
    folder = args.folder
    shots = SITE / "shots"
    shots.mkdir(parents=True, exist_ok=True)
    missing = []
    for out, (names, crop, width) in (LAKE if args.lake else IMAGES).items():
        source = find(folder, names)
        if source is None:
            missing.append(out)
            continue
        size = render(source, crop, width, shots / out)
        print(f"{out:22} {size[0]}x{size[1]}  from {source.name}")

    icons = SITE / "icons"
    icons.mkdir(parents=True, exist_ok=True)
    for sprite in sorted(SPRITES.glob("*.png")):
        shutil.copy2(sprite, icons / sprite.name)
    shutil.copy2(ROOT / "src/main/resources/assets/pocket/icon.png", SITE / "pocket.png")

    if missing:
        print("No screenshot found for: " + ", ".join(missing), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
