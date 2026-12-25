#!/usr/bin/env python3
"""Refresh the website's screenshots and icons from the mod.

Screenshots come from the client game tests (./gradlew runClientGameTest), which save them as
build/run/clientGameTest/screenshots/NNNN_<name>.png. The UI and staged scenes use separate runs.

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

# The client tests set the window size and GUI scale for each of these shots.
# Use pixel boundaries so small controls keep their native, sharp pixel lettering.
# Output name: (screenshot, optional crop in source pixels: left, top, right, bottom).
COMMAND = (144, 24, 1136, 280)
BUILDER_PANEL = (854, 86, 1910, 966)
# Map buttons the site does not show.
UNUSED_ICONS = {"edit", "hide", "share", "show"}
IMAGES = {
    "command-selector.webp": ("command-editor-selector-1080p-gui3", (0, 0, 1920, 612)),
    "lamp-filter.webp": ("lamp-filter", (189, 126, 1089, 594)),
    "lamp-empty.webp": ("encyclopedia-lamp-empty-1080p-gui3", None),
    "lamp-lit.webp": ("lamp-lit-1080p-gui3", None),
    "stair-gaps.webp": ("block-encyclopedia-internal-hitboxes", (24, 240, 1257, 702)),
    "zombie-attributes.webp": ("zombie-attributes", (24, 240, 1257, 702)),
    "zombie-spawning.webp": ("zombie-spawning", (24, 240, 1257, 702)),
    "drop-condition.webp": ("loot-tooltip", (24, 240, 1257, 702)),
    "map-sync.webp": ("pocket-settings-map-sync-1080p-gui4", (508, 322, 1860, 876)),
    "create-scan.webp": ("map-selection-scan", (0, 0, 1280, 584)),
    "scan-pending.webp": ("map-scan-areas", None),
    "scan-hidden.webp": ("map-scan-areas-off", None),
    "drops.webp": ("loot-drops", (24, 240, 1257, 702)),
    "give.webp": ("give-summon-item-options-1080p-gui3", None),
    "give-panel.webp": ("give-summon-item-options-1080p-gui3", BUILDER_PANEL),
    "summon.webp": ("give-summon-entities-1080p-gui3", None),
    "summon-panel.webp": ("give-summon-entities-1080p-gui3", BUILDER_PANEL),
    "command-editor.webp": ("command-editor-give-1080p-gui4", None),
    "command-item.webp": ("command-editor-item-1080p-gui4", None),
    "command-block.webp": ("command-block-absolute", COMMAND),
    "command-relative.webp": ("command-block-relative", COMMAND),
}

# The lake tour is a separate, opt-in game test. Keep matching views registered
# to the same part of the frame so switching settings doesn't move the subject.
CHARGE = (610, 314, 1410, 764)
BLAST = (240, 135, 1680, 945)
SAMPLES = (365, 276, 1325, 816)
LAKE_UI = {
    "settings.webp": ("lake-settings", None),
    "settings-pickup.webp": ("lake-pickup", None),
    "map-zoom.webp": ("lake-zoom", (516, 330, 1852, 674)),
    "map-2d.webp": ("lake-flat", None),
    "map-night.webp": ("lake-night", None),
    "map-menu.webp": ("lake-menu", (712, 446, 1576, 914)),
    "map-selection.webp": ("lake-selection", None),
    "map-heatmap.webp": ("lake-heat", None),
    "waypoint-chat.webp": ("lake-chat", (0, 850, 824, 950)),
    "waypoints.webp": ("lake-waypoints", (40, 40, 1880, 1040)),
    "blocks.webp": ("lake-grindstone", (32, 120, 1888, 1020)),
    "entities.webp": ("lake-zombie", (32, 120, 1888, 1056)),
    "scans.webp": ("lake-saved", None),
    "scans-panel.webp": ("lake-saved", (752, 116, 1904, 972)),
    "color-picker.webp": ("lake-picker", None),
    **{
        f"map-{name}.webp": (f"lake-{name}", None)
        for name in ("detail", "texture", "classic", "roof", "caverns")
    },
}
LAKE = {
    **LAKE_UI,
    "waypoint-world.webp": ("lake-pin", (288, 0, 1632, 756)),
    "minimap-square.webp": ("lake-minimap-square", None),
    "minimap-circle.webp": ("lake-minimap-circle", None),
    "hitboxes.webp": ("lake-lantern", (400, 245, 1520, 875)),
    "ranges.webp": ("lake-range", None),
    "plate.webp": ("lake-plate", (280, 0, 1640, 765)),
    "merge.webp": ("lake-merge", (400, 190, 1520, 820)),
    "lake-scan.webp": ("lake-scan", None),
    "scan-outlines.webp": ("lake-outlines", None),
    "scan-area.webp": ("lake-area", (350, 240, 1502, 888)),
    "projectile.webp": ("lake-projectile", CHARGE),
    "projectile-pass.webp": ("lake-pass", CHARGE),
    "entity-data.webp": ("lake-data", (240, 160, 1680, 970)),
    "tracker.webp": ("lake-trail", (336, 200, 1584, 902)),
    "intersections.webp": ("lake-cells", (224, 206, 1696, 1034)),
    "exposure.webp": ("lake-rays", SAMPLES),
    "exposure-points.webp": ("lake-points", SAMPLES),
    "sphere.webp": ("lake-sphere", BLAST),
    "power.webp": ("lake-power", BLAST),
    "portal-link.webp": ("lake-link", (40, 200, 1880, 890)),
    "portal-grid.webp": ("lake-grid", (304, 232, 1616, 970)),
    "og.jpg": ("lake-range", None),
    **{
        f"{prefix}-{i}.webp": (f"lake-{prefix}-{i}", None)
        for prefix in ("orbit", "flat-orbit")
        for i in range(4)
    },
}


def render(source, crop, target):
    with Image.open(source) as image:
        image = image.convert("RGB")
        if crop:
            if crop[2] > image.width or crop[3] > image.height:
                raise ValueError(f"{source.name} is too small for {target.name}: {image.size}")
            image = image.crop(crop)
        if target.name in IMAGES or target.name in LAKE_UI:
            image.save(target, "WEBP", lossless=True, method=6)
        elif target.suffix == ".jpg":
            image.thumbnail((1200, 675), Image.Resampling.LANCZOS)
            image.save(target, "JPEG", quality=86, optimize=True, progressive=True)
        else:
            image.thumbnail((1600, 900), Image.Resampling.LANCZOS)
            image.save(target, "WEBP", quality=90, method=6)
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
    for out, (name, crop) in (LAKE if args.lake else IMAGES).items():
        source = max(folder.glob(f"[0-9][0-9][0-9][0-9]_{name}.png"), default=None)
        if source is None:
            missing.append(out)
            continue
        size = render(source, crop, shots / out)
        print(f"{out:22} {size[0]}x{size[1]}  from {source.name}")

    icons = SITE / "icons"
    icons.mkdir(parents=True, exist_ok=True)
    for sprite in sorted(SPRITES.glob("*.png")):
        if sprite.stem not in UNUSED_ICONS:
            shutil.copy2(sprite, icons / sprite.name)
    shutil.copy2(ROOT / "src/main/resources/assets/pocket/icon.png", SITE / "pocket.png")

    if missing:
        print("No screenshot found for: " + ", ".join(missing), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
