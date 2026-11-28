package dev.craftyplayz.craftyvaults;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CraftyVaultsClient implements ClientModInitializer {
	static final Logger LOGGER = LoggerFactory.getLogger("craftyvaults");
	static final int PROTOCOL_VERSION = 2;
	// client -> server
	private static final int HELLO = 0, EDITOR_OPEN = 3, CLICK = 4, DRAG = 5, EDITOR_CLOSE = 7, OPEN_STATION = 8, STONECUTTER_SELECT = 9;
	// server -> client
	private static final int INFO = 0, PAGE = 1, SLOT = 2, PANEL = 3, PANEL_CLOSED = 4, OPEN_EDITOR = 5, CONTAINER = 6, STONECUTTER_RECIPES = 7;
	static final int AREA_VAULT = 0, AREA_PANEL = 1, AREA_PLAYER = 2, AREA_OUTSIDE = 3, AREA_CRAFT = 4, AREA_STONECUTTER = 5, AREA_ENDER = 6;
	static final int PICKUP = 0, QUICK_MOVE = 1, SWAP = 2, THROW = 3, OPEN_SHULKER = 4, MOVE_ONE = 5, PULL = 6, CRAFT_SHULKER = 7;
	static final int PANELS = 4, PANEL_SLOTS = 27;
	private static final int MAX_SLOTS = 54, MAX_PAGES = 1000, MAX_DRAG = 200, MAX_RECIPES = 1024;

	/** A slot address (PROTOCOL.md "Slot addresses"). */
	record Addr(int area, int index, int slot) {}

	/** An open shulker panel: the vault slot holding the shulker and its 27 slots. */
	record Panel(int page, int slot, ItemStack[] items) {}

	// Client-thread-only state, read by VaultOverviewScreen.
	static boolean infoReceived;
	static boolean versionMismatch;
	static int pageCount;
	static int rows;
	/** Bit i = the player may open station i (PROTOCOL.md OPEN_STATION). */
	static int stationMask;
	/** Shulker panels (page, slot) to reopen once their pages arrive. */
	private static List<int[]> restorePending = List.of();
	static final Map<Integer, ItemStack[]> pages = new HashMap<>();
	static final Panel[] panels = new Panel[PANELS];
	/** Mirror of the server's shift-click "focus": the vault page or panel last clicked in. */
	static int focusArea = AREA_VAULT, focusIndex = 1;
	/** Inline stations (PROTOCOL.md areas 4-6): crafting grid 0..8 + result 9, stonecutter input + result, ender chest. */
	static final ItemStack[] craft = new ItemStack[10], stonecutter = new ItemStack[2], ender = new ItemStack[27];
	static List<ItemStack> stonecutterRecipes = List.of();
	static int stonecutterSelected = -1;
	static { resetStations(); }

	private static KeyMapping openKey;

	@Override
	public void onInitializeClient() {
		PayloadTypeRegistry.clientboundPlay().register(VaultPayload.TYPE, VaultPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(VaultPayload.TYPE, VaultPayload.CODEC);
		ClientPlayNetworking.registerGlobalReceiver(VaultPayload.TYPE,
				(payload, ctx) -> receive(payload.data(), ctx.player().registryAccess()));

		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("craftyvaults", "main"));
		// Unbound by default (owner's choice: /vault opens it); still listed in Controls.
		openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.craftyvaults.open", InputConstants.UNKNOWN.getValue(), category));

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			reset();
			if (ClientPlayNetworking.canSend(VaultPayload.TYPE)) sendInt(HELLO, PROTOCOL_VERSION);
		});
		// Paper may register its channels after JOIN fired, so also say HELLO once the channel shows up.
		ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) -> {
			if (channels.contains(VaultPayload.TYPE.id())) {
				client.execute(() -> {
					if (!infoReceived && client.getConnection() != null) sendInt(HELLO, PROTOCOL_VERSION);
				});
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (openKey.consumeClick()) openOverview(client);
			if (client.gui.screen() instanceof VaultOverviewScreen) PanelRules.tick();
		});
	}

	private static void reset() {
		infoReceived = false;
		versionMismatch = false;
		pageCount = 0;
		rows = 0;
		stationMask = 0;
		restorePending = List.of();
		pages.clear();
		Arrays.fill(panels, null);
		resetStations();
	}

	private static void resetStations() {
		for (ItemStack[] a : new ItemStack[][] {craft, stonecutter, ender}) Arrays.fill(a, ItemStack.EMPTY);
		stonecutterRecipes = List.of();
		stonecutterSelected = -1;
	}

	/** Item array of an inline station area, or null. */
	static ItemStack[] station(int area) {
		return switch (area) {
			case AREA_CRAFT -> craft;
			case AREA_STONECUTTER -> stonecutter;
			case AREA_ENDER -> ender;
			default -> null;
		};
	}

	private static void openOverview(Minecraft client) {
		if (client.player == null || client.gui.screen() instanceof VaultOverviewScreen) return;
		if (client.getConnection() == null || !ClientPlayNetworking.canSend(VaultPayload.TYPE) || versionMismatch) {
			client.player.sendOverlayMessage(Component.literal(versionMismatch
					? "CraftyVaults: server uses a different protocol version"
					: "CraftyVaults is not available on this server"));
			return;
		}
		pages.clear();
		Arrays.fill(panels, null);
		resetStations();
		focusArea = AREA_VAULT;
		focusIndex = 1;
		restorePending = VaultNames.openPanels();
		PanelRules.editorOpened();
		client.gui.setScreen(new VaultOverviewScreen());
		send(EDITOR_OPEN, out -> {});
	}

	static void editorClosed() {
		// Remember open shulkers (in panel order) so the next open, or the return from a station, reopens them.
		if (restorePending.isEmpty()) {
			List<int[]> open = new java.util.ArrayList<>();
			for (int i = 0; i < PANELS; i++) if (panels[i] != null) open.add(new int[] {panels[i].page(), panels[i].slot(), i});
			VaultNames.saveOpenPanels(open);
		}
		restorePending = List.of();
		Arrays.fill(panels, null);
		if (Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(VaultPayload.TYPE)) {
			send(EDITOR_CLOSE, out -> {});
		}
	}

	static void click(Addr addr, int action, int button) {
		if (addr.area() == AREA_VAULT || addr.area() == AREA_PANEL || addr.area() == AREA_ENDER) {
			focusArea = addr.area();
			focusIndex = addr.area() == AREA_ENDER ? 0 : addr.index();
		}
		send(CLICK, out -> {
			writeAddress(out, addr);
			out.writeByte(action);
			out.writeByte(button);
		});
	}

	static void openStation(int station) {
		send(OPEN_STATION, out -> out.writeByte(station));
	}

	static void stonecutterSelect(int index) {
		sendInt(STONECUTTER_SELECT, index);
	}

	/** Once every saved panel's page has arrived, reopen those that still hold a single shulker, in panel order. */
	private static void tryRestore() {
		if (restorePending.isEmpty()) return;
		// Pages above the current limit (rank lost) never arrive: don't wait for them.
		for (int[] p : restorePending) if (p[0] <= pageCount && !pages.containsKey(p[0])) return;
		for (int[] p : restorePending) {
			ItemStack[] page = pages.get(p[0]);
			if (page == null) continue;
			ItemStack s = p[1] >= 0 && p[1] < page.length ? page[p[1]] : ItemStack.EMPTY;
			if (s.getCount() == 1 && net.minecraft.world.level.block.Block.byItem(s.getItem()) instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
				Addr a = new Addr(AREA_VAULT, p[0], p[1]);
				int button = p[2] >= 0 && p[2] < PANELS ? p[2] + 1 : 0; // back into the same spot
				if (button > 0) PanelRules.expect(p[2]); // don't auto-fill a spot that is being restored
				send(CLICK, out -> { writeAddress(out, a); out.writeByte(OPEN_SHULKER); out.writeByte(button); });
			}
		}
		restorePending = List.of();
	}

	static boolean restoreDone() {
		return restorePending.isEmpty();
	}

	/** Opens the shulker at vault slot {@code a} in panel {@code panel}, replacing what it shows (PROTOCOL.md OPEN_SHULKER). */
	static void openShulkerIn(Addr a, int panel) {
		send(CLICK, out -> { writeAddress(out, a); out.writeByte(OPEN_SHULKER); out.writeByte(panel + 1); });
	}

	/** Crafts a shulker box from vault shells and a chest into empty vault slot {@code a}, then opens it in {@code panel}. */
	static void craftShulkerIn(Addr a, int panel) {
		send(CLICK, out -> { writeAddress(out, a); out.writeByte(CRAFT_SHULKER); out.writeByte(panel + 1); });
	}

	static void drag(int button, List<Addr> addresses) {
		int count = Math.min(addresses.size(), MAX_DRAG);		send(DRAG, out -> {
			out.writeByte(button);
			out.writeInt(count);
			for (int i = 0; i < count; i++) writeAddress(out, addresses.get(i));
		});
	}

	private static void writeAddress(DataOutputStream out, Addr addr) throws IOException {
		out.writeByte(addr.area());
		out.writeInt(addr.index());
		out.writeInt(addr.slot());
	}

	private interface Body {
		void write(DataOutputStream out) throws IOException;
	}

	private static void sendInt(int id, int value) {
		send(id, out -> out.writeInt(value));
	}

	private static void send(int id, Body body) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(16);
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(id);
			body.write(out);
		} catch (IOException e) {
			throw new IllegalStateException(e); // a byte array stream never throws
		}
		ClientPlayNetworking.send(new VaultPayload(bytes.toByteArray()));
	}

	private static void receive(byte[] data, HolderLookup.Provider registries) {
		try {
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
			int id = in.readUnsignedByte();
			if (id != INFO && versionMismatch) return;
			switch (id) {
				case INFO -> readInfo(in);
				case PAGE -> readPage(in, data.length, registries);
				case SLOT -> readSlot(in, data.length, registries);
				case PANEL -> readPanel(in, data.length, registries);
				case PANEL_CLOSED -> {
					int panel = in.readInt();
					if (panel >= 0 && panel < PANELS && panels[panel] != null) {
						// Same rule as the server: focus falls back to the panel's vault page.
						if (focusArea == AREA_PANEL && focusIndex == panel) {
							focusArea = AREA_VAULT;
							focusIndex = panels[panel].page();
						}
						panels[panel] = null;
					}
				}
				case OPEN_EDITOR -> openOverview(Minecraft.getInstance());
				case CONTAINER -> {
					ItemStack[] target = station(in.readUnsignedByte());
					int count = in.readInt();
					if (target == null || count < 0 || count > target.length) throw new IOException("Bad container count " + count);
					for (int i = 0; i < count; i++) target[i] = readItem(in, data.length, registries);
				}
				case STONECUTTER_RECIPES -> {
					int selected = in.readInt(), count = in.readInt();
					if (count < 0 || count > MAX_RECIPES) throw new IOException("Bad recipe count " + count);
					List<ItemStack> recipes = new java.util.ArrayList<>(count);
					for (int i = 0; i < count; i++) recipes.add(readItem(in, data.length, registries));
					stonecutterRecipes = recipes;
					stonecutterSelected = selected;
				}
				default -> LOGGER.debug("Unknown CraftyVaults packet id {}", id);
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("Bad CraftyVaults packet", e);
		}
	}

	private static void readInfo(DataInputStream in) throws IOException {
		int version = in.readInt();
		if (version != PROTOCOL_VERSION) {
			LOGGER.warn("CraftyVaults protocol mismatch: server {}, client {}", version, PROTOCOL_VERSION);
			versionMismatch = true;
			return;
		}
		versionMismatch = false;
		pageCount = Math.clamp(in.readInt(), 0, MAX_PAGES);
		rows = Math.clamp(in.readInt(), 1, MAX_SLOTS / 9);
		stationMask = in.available() >= 4 ? in.readInt() : 0;
		infoReceived = true;
	}

	private static void readPage(DataInputStream in, int maxBytes, HolderLookup.Provider registries) throws IOException {
		int page = in.readInt();
		int slotCount = in.readInt();
		int itemCount = in.readInt();
		if (page < 1 || page > MAX_PAGES || slotCount < 0 || slotCount > MAX_SLOTS || itemCount < 0 || itemCount > slotCount) {
			throw new IOException("Bad page header: page=" + page + " slots=" + slotCount + " items=" + itemCount);
		}
		ItemStack[] slots = new ItemStack[slotCount];
		Arrays.fill(slots, ItemStack.EMPTY);
		for (int i = 0; i < itemCount; i++) {
			int slot = in.readInt();
			if (slot < 0 || slot >= slotCount) throw new IOException("Bad item slot " + slot);
			slots[slot] = readItem(in, maxBytes, registries);
		}
		pages.put(page, slots);
		tryRestore();
	}

	private static void readSlot(DataInputStream in, int maxBytes, HolderLookup.Provider registries) throws IOException {
		int area = in.readUnsignedByte();
		int index = in.readInt();
		int slot = in.readInt();
		ItemStack item = readItem(in, maxBytes, registries);
		ItemStack[] target = switch (area) {
			case AREA_VAULT -> pages.get(index);
			case AREA_PANEL -> index >= 0 && index < PANELS && panels[index] != null ? panels[index].items() : null;
			default -> station(area);
		};
		if (target != null && slot >= 0 && slot < target.length) target[slot] = item;
	}

	private static void readPanel(DataInputStream in, int maxBytes, HolderLookup.Provider registries) throws IOException {
		int panel = in.readInt();
		int page = in.readInt();
		int slot = in.readInt();
		if (panel < 0 || panel >= PANELS) throw new IOException("Bad panel " + panel);
		ItemStack[] items = new ItemStack[PANEL_SLOTS];
		for (int i = 0; i < PANEL_SLOTS; i++) items[i] = readItem(in, maxBytes, registries);
		panels[panel] = new Panel(page, slot, items);
		PanelRules.panelOpened(panel);
	}

	/** {@code int length} then gzip NBT bytes; -1 = empty slot. */
	private static ItemStack readItem(DataInputStream in, int maxBytes, HolderLookup.Provider registries) throws IOException {
		int length = in.readInt();
		if (length == -1) return ItemStack.EMPTY;
		if (length < 0 || length > maxBytes) throw new IOException("Bad item length " + length);
		byte[] item = new byte[length];
		in.readFully(item);
		// Bounded quota instead of unlimitedHeap(): the bytes are gzip from an untrusted server.
		CompoundTag tag = NbtIo.readCompressed(new ByteArrayInputStream(item), NbtAccounter.create(16L * 1024 * 1024));
		return ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag)
				.resultOrPartial(err -> LOGGER.warn("Could not decode CraftyVaults item: {}", err))
				.orElse(ItemStack.EMPTY);
	}
}
