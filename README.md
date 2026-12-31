# Pocket

A Fabric mod for Minecraft that lets you inspect game mechanics, explore worlds with a 2D/3D map, scan for blocks, and build commands visually.

Works in singleplayer and multiplayer, and is **optional on servers**.

Docs and screenshots: **[oqydhygf.github.io/pocket](https://oqydhygf.github.io/pocket/)**

## Requirements

- **Minecraft** 26.2
- **Fabric Loader** 0.19.3+
- **Fabric API**
- **Java** 25

## Installation

**Upgrading from 1.4.0 or earlier?** Close Minecraft and back up `config/pocket/maps/` and `config/pocket/scans/` first. Older versions cannot read map tiles saved by 1.5.0 or scan files containing a stopped scan. [Upgrade and rollback instructions](.github/release-notes/1.5.0.md)

1. Download `pocket-<version>.jar` from the [latest release](https://github.com/oQyDhYGf/pocket/releases/latest) (or build it from source with `./gradlew assemble` → `build/libs/pocket-<version>.jar`).
2. Put the JAR (not `-sources`) and **Fabric API** into your `mods` folder.
3. Launch Minecraft and press **`U`** (or run `/pocket`) to open the menu.

All overlays start disabled. Every tool shares one top tab bar, and saved data lives in `config/pocket/`.

## Features

### World Map & Waypoints
- **2D Map** — Textured terrain with height shading, biome tinting, block light by day or night (following the world's time or fixed), a Nether caverns toggle, scan heatmaps, and right-click actions (teleport, copy coordinates, add waypoint). Go to typed coordinates from the toolbar, set both zoom limits with the **2D map zoom** slider (1/128 to 128 pixels per block), and hold right-click and drag from one corner chunk to the other to select an area of chunks (a right click away from it clears it), which stays selected while you play in that world. The selection and the outline of the chunk under the cursor take their colors from **Selection color** and **Hover outline color**. With **Scan areas** on, the areas of saved scans appear in each scan's area color, with the chunks a scan has yet to check striped; each scan can be hidden from the map apart from its outline in game. Turn off **Record map** to stop saving the map, and see or clear the space this world's map takes, under Settings → Map → Recording.
- **Minimap** — Local-only HUD minimap using saved and live-recorded 2D tiles (never requests chunks from the server), with configurable corner, size, zoom, north-up or player-up rotation, square or circular shape, and waypoint markers.
- **3D Voxel View** — Tilt smoothly from 2D into a rotatable 3D view in singleplayer or on servers with Pocket installed.
- **Waypoints** — Per-world personal waypoints with optional in-world markers and beams, clickable waypoint sharing in chat, and server-synced shared waypoints when Pocket is installed on the server (with owner/operator edit permissions and per-player show/hide toggles).

### Command Tools
- **Give & Summon** — Inventory-style builder for items (enchantments, trims, attributes, lore, custom icons, block state and block entity data) and entities (entity-specific NBT, owners, motion, equipment, effects, riders).
- **Command Editor** — Multi-line, syntax-colored editor with Tab completion and structured fields for selectors, coordinates, items, blocks, and NBT (`Ctrl+E` / `Cmd+E` from chat).
- **Command Block QoL** — Auto-wrapping command input with one-click **Relative ↔ Absolute** coordinate conversion.

### Mechanics Overlays
- **Ranges** — Block detection ranges (sculk, pressure plates, detector rails, etc.), item pickup/merge ranges, and mob search volumes.
- **Explosions** — Live explosion spheres and entity exposure rays.
- **Hitboxes & Entity Data** — Past/current entity hitbox trails, overlapped block cells, internal block collision grids, and live entity data labels.
- **Nether Portals** — Scaled other-dimension chunk borders and portal linking range preview (`/pocket portal`).
- **Projectile Reach Limit** — Optionally cap how far away your crosshair targets hittable projectiles (like fireballs or shulker bullets).

### Block Scans
Highlight specific blocks or `#tags` across loaded chunks or a target area (`/pocket scan <blocks>`), save reusable presets, give each scan's area its own color, and use the built-in `#pocket:immovable` tag to find piston-immovable blocks.

### Encyclopedias
- **Blocks** — Customizable table with sortable columns, a unified **Properties** picker (shape, per-face support, physics, redstone, updates, light, mining tool/tier, fire, map color, and more), `#tag` search with suggestions, state filtering (**Match: default state** / **any state**), **Give** and **Copy ID** actions, and collision shapes down to individual cells.
- **Entities** — Same table workflow for hitbox, baby, and spawn space dimensions, base attributes, traits (undead, leashable, bucketable, shearable, saddleable, and more), spawning rules, tracking ranges, `#tag` search, and **Summon** / **Copy ID** actions. Choose pixels or blocks independently for each encyclopedia under Settings → Encyclopedias.
- **Mob Drops** — Compare chances and average counts without Looting and with Looting III. Hover for conditions such as burning or slime size. Simulated odds are marked ≈. Requires singleplayer or Pocket on the server.

## Controls & Commands

Keybinds can be changed under **Controls → Pocket** (including unbound keys for the command editor, give & summon, adding and toggling waypoints, toggling the minimap, and selecting a Nether portal).

| Tool | Shortcut / Command |
| --- | --- |
| Settings & tool hub | **`U`** or `/pocket` |
| World map | **`M`** or `/pocket map` |
| Map: center on player / select chunks | **`C`** / hold right-click and drag from corner to corner (right-click elsewhere to clear) |
| Give & summon | `/pocket give`, `/pocket summon` |
| Command editor | `/pocket command [cmd]`, or **`Ctrl+E`** (`Cmd+E`) in chat |
| Block scans | `/pocket scan <blocks\|preset> [x1 y1 z1 x2 y2 z2]` |
| Add waypoint | `/pocket waypoint add [<x y z> [<name>]]` |
| Nether portal preview | `/pocket portal [clear]` |
| Server settings | `/pocketserver [key] [value]` (admins, on a server with Pocket) |
| Encyclopedias | `/pocket blocks`, `/pocket entities` |

## Optional Server Install

Pocket works client-side on vanilla servers using client estimates and local 2D map recording. Installing the same JAR on a Fabric server unlocks:

- Exact server-side entity positions, hitboxes, explosion rays, and entity data.
- Server-streamed unseen and updated map chunks, a **map sync** that downloads every chunk the server has saved in a dimension in the background (with **Fast map sync** on, as fast as the server can read them), and the **3D map view**.
- Mob drop chances in the entity encyclopedia, read from the server's loot tables (including data-pack changes).
- **Shared waypoints** synced across Pocket players (stored in `data/pocket-shared-waypoints.json` on the server; personal waypoints and per-player visibility toggles stay local).

On first start, the server creates `config/pocket/server.json`, and edits apply live. If the file cannot be read when the server starts, every server feature stays off until it is fixed; a broken edit while the server runs keeps the settings in use. The map features are limited to operators by default (the host of a singleplayer or LAN world counts as one); entity, explosion, drop and shared waypoint sync go to every player unless limited:

| Key | Default | Meaning |
| --- | --- | --- |
| `allowMapFill` / `mapFillOperatorsOnly` | `true` / `true` | Send map chunks a player has not explored, and updates of explored ones. Reveals unexplored terrain. |
| `allowMapSync` / `mapSyncOperatorsOnly` | `true` / `true` | Let players who may fill the map sync a whole dimension at once. Reveals how far the world was explored and, from save times, roughly where players were recently. |
| `allowFastMapSync` / `fastMapSyncOperatorsOnly` | `true` / `true` | Let players who may sync do it as fast as the server can read the chunks (the client's **Fast map sync** setting), past `mapFillChunksPerSecond`. Keeps the server's disk busy while it runs. |
| `allow3DView` / `view3DOperatorsOnly` | `true` / `true` | Stream blocks for the 3D view, underground included (works like x-ray). |
| `allowEntitySync` / `entitySyncOperatorsOnly` | `true` / `false` | Send exact entity data, and piston and shulker box shapes, for what a player can already see. Who lit TNT or fired a projectile goes to operators only either way. |
| `allowExplosionSync` / `explosionSyncOperatorsOnly` | `true` / `false` | Send what caused each explosion and which of its rays reach nearby entities. |
| `allowLootSync` / `lootSyncOperatorsOnly` | `true` / `false` | Send mob drop chances from the loot tables, data-pack changes included. |
| `allowWaypointSync` / `waypointSyncOperatorsOnly` | `true` / `false` | Sync shared waypoints between Pocket players on this server. |
| `maxSharedWaypoints` | `256` | Maximum number of shared waypoints stored for this world (1–2048). |
| `max3DAreaChunks` | `256` | Largest area, in chunks, the 3D view may show at once (1–1024). |
| `mapFillChunksPerSecond` | `64` | Per-player rate for map chunks, shared with map sync, which only gets what the map view leaves (a fast sync skips the rate and goes ahead while the map view waits for it); checking an unchanged chunk costs ⅛, reading a region's header for a sync costs 1 (1–2048). |
| `view3DChunksPerSecond` | `16` | Per-player rate for 3D chunks (1–512). |

Admins (and the host of a singleplayer or LAN world) can also change them in game or from the server console with `/pocketserver`: on its own it lists every setting, `/pocketserver <key>` explains one, and `/pocketserver <key> <value>` changes it, saved to the file and applied at once. While the file cannot be read, the command leaves it alone so the edits in it are not lost.

## Development

```bash
./gradlew assemble                          # Build the mod JAR only
./gradlew build                             # Build + unit tests, formatting, and translation checks (needs python3)
python3 scripts/update_translations.py      # Sync en_us.json after changing UI text
./gradlew runClientGameTest -PgameTests=map # Run client game tests (comma-separated categories, or omit for all)
```

### Website

The site in `site/` is static HTML, CSS and JavaScript. The Pages workflow publishes it to GitHub Pages when it changes on `main`.

To refresh the screenshots, use a graphical session and Pillow with WebP support. Export each run before starting the next one, since the client tests replace the screenshot folder.

```bash
./gradlew runClientGameTest -PgameTests=settings,encyclopedia,commands,map
python3 scripts/update_site_images.py
./gradlew runClientGameTest -PgameTests=site
python3 scripts/update_site_images.py --lake
```

The `site` run stages the cabin, dock and Nether portals in a fresh world. For comparisons, keep the camera fixed between settings and use the same crop in `scripts/update_site_images.py` for both views.

### Releasing

1. Set `version` in `gradle.properties` and commit.
2. Tag the commit and push the tag: `git tag v1.0.0 && git push origin v1.0.0`.

The Release workflow checks that the tag matches `version`, runs `./gradlew build`, and publishes a GitHub release with the mod and sources JARs attached.

## License

MIT — see [LICENSE](LICENSE).
