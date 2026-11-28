# CraftyVaults (Fabric)

Client-side Fabric mod for Minecraft 26.3. It's a companion to the CraftyVaults Paper plugin and shows
all your vault pages at once in one scrollable screen, like the SkyBlock storage-overlay mods.

- Press **V** (rebindable under Controls > CraftyVaults) to open the overview.
- Hover an item for its tooltip. Click a page to open that vault page as a normal chest.
- The server needs the CraftyVaults plugin. On other servers the mod does nothing except show a short
  message when you press the key.

Requires Fabric Loader 0.20.1+ and Fabric API. The wire protocol is described in the plugin's `PROTOCOL.md`.

## Build

```
./gradlew build
```

The jar goes to `build/libs/craftyvaults-<version>.jar`.

## Item Scroller-style controls (vault editor)

| Input | Effect |
|---|---|
| Alt + wheel down over an item | Move 1 item to the other side (vault/shulker ↔ inventory) |
| Alt + Shift + wheel down | Move the whole stack |
| Alt + Ctrl + wheel down | Move every matching stack in that box |
| Alt + wheel up over an item | Pull 1 matching item into that slot |
| Alt + Shift + wheel up | Pull matching items until the stack is full |
| Shift + drag | Shift-click every slot you drag over |
| Ctrl + Shift + click | Move every matching stack in that box |
| Ctrl + Alt + Shift + click | Move everything in that box |
| Right-click a vault title | Rename it (client-side) |

Plain mouse wheel scrolls the vault rows. Items from the inventory go to the vault or shulker you
last clicked in (outlined in white).

## Stations

The editor picks one of two layouts each frame, whichever fits the window at the larger whole-pixel
scale (wide on a tie):

- **Wide:** a column left of the vaults with an inline Crafting grid and Stonecutter, then Smithing and
  Grindstone buttons; a column on the right with your Ender Chest (inline), then Anvil, Loom and
  Cartography buttons. Inline slots work like any other slot (click, shift-click, drag, number keys,
  Alt-wheel, move-all); result slots only take click, shift-click (craft repeatedly) and Q. Click a
  stonecutter recipe to select it; scroll over the recipes to see more. Shift-click from the inventory
  goes to the Ender Chest after you last clicked in it.
- **Compact:** a slim icon rail left of the vaults that opens every station as its vanilla menu.

Stations only show if the server gives you their permission.
