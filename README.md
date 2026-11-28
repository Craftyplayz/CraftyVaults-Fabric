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
