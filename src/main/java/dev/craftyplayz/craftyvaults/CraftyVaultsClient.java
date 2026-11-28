package dev.craftyplayz.craftyvaults;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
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
	static final int PROTOCOL_VERSION = 1;
	private static final int HELLO = 0, REQUEST_PAGE = 1, OPEN_PAGE = 2; // client -> server
	private static final int INFO = 0, PAGE = 1; // server -> client
	// Server rate-limits at ~60 requests/s; 2 per tick = 40/s.
	private static final int REQUESTS_PER_TICK = 2;
	private static final int MAX_SLOTS = 54;

	// Client-thread-only state, read by VaultOverviewScreen.
	static boolean infoReceived;
	static boolean versionMismatch;
	static int pageCount;
	static int rows;
	static final Map<Integer, ItemStack[]> pages = new HashMap<>();
	private static boolean requestAllOnInfo;
	private static int nextRequest; // next page to request, 0 = none queued

	private static KeyMapping openKey;

	@Override
	public void onInitializeClient() {
		PayloadTypeRegistry.clientboundPlay().register(VaultPayload.TYPE, VaultPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(VaultPayload.TYPE, VaultPayload.CODEC);
		ClientPlayNetworking.registerGlobalReceiver(VaultPayload.TYPE,
				(payload, ctx) -> receive(payload.data(), ctx.player().registryAccess()));

		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("craftyvaults", "main"));
		openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.craftyvaults.open", InputConstants.KEY_V, category));

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			reset();
			if (ClientPlayNetworking.canSend(VaultPayload.TYPE)) send(HELLO, PROTOCOL_VERSION);
		});
		// Paper may register its channels after JOIN fired, so also say HELLO once the channel shows up.
		ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) -> {
			if (channels.contains(VaultPayload.TYPE.id())) {
				client.execute(() -> {
					if (!infoReceived && client.getConnection() != null) send(HELLO, PROTOCOL_VERSION);
				});
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
		ClientTickEvents.END_CLIENT_TICK.register(CraftyVaultsClient::tick);
	}

	private static void reset() {
		infoReceived = false;
		versionMismatch = false;
		pageCount = 0;
		rows = 0;
		pages.clear();
		requestAllOnInfo = false;
		nextRequest = 0;
	}

	private static void tick(Minecraft client) {
		while (openKey.consumeClick()) openOverview(client);
		for (int i = 0; i < REQUESTS_PER_TICK && nextRequest > 0; i++) {
			if (nextRequest > pageCount || client.getConnection() == null) {
				nextRequest = 0;
				break;
			}
			send(REQUEST_PAGE, nextRequest++);
		}
	}

	private static void openOverview(Minecraft client) {
		if (client.player == null) return;
		if (client.getConnection() == null || !ClientPlayNetworking.canSend(VaultPayload.TYPE) || versionMismatch) {
			client.player.sendOverlayMessage(Component.literal(versionMismatch
					? "CraftyVaults: server uses a different protocol version"
					: "CraftyVaults is not available on this server"));
			return;
		}
		pages.clear();
		infoReceived = false;
		requestAllOnInfo = true;
		nextRequest = 0;
		send(HELLO, PROTOCOL_VERSION);
		client.gui.setScreen(new VaultOverviewScreen());
	}

	static void openPage(int page) {
		send(OPEN_PAGE, page);
	}

	private static void send(int id, int value) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(5);
		try (DataOutputStream out = new DataOutputStream(bytes)) {
			out.writeByte(id);
			out.writeInt(value);
		} catch (IOException e) {
			throw new IllegalStateException(e); // a byte array stream never throws
		}
		ClientPlayNetworking.send(new VaultPayload(bytes.toByteArray()));
	}

	private static void receive(byte[] data, HolderLookup.Provider registries) {
		try {
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
			int id = in.readUnsignedByte();
			switch (id) {
				case INFO -> readInfo(in);
				case PAGE -> readPage(in, data.length, registries);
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
			requestAllOnInfo = false;
			return;
		}
		pageCount = Math.max(0, in.readInt());
		rows = Math.clamp(in.readInt(), 1, MAX_SLOTS / 9);
		infoReceived = true;
		if (requestAllOnInfo) {
			requestAllOnInfo = false;
			nextRequest = pageCount > 0 ? 1 : 0;
		}
	}

	private static void readPage(DataInputStream in, int maxBytes, HolderLookup.Provider registries) throws IOException {
		int page = in.readInt();
		int slotCount = in.readInt();
		int itemCount = in.readInt();
		if (slotCount < 0 || slotCount > MAX_SLOTS || itemCount < 0 || itemCount > slotCount) {
			throw new IOException("Bad page header: slots=" + slotCount + " items=" + itemCount);
		}
		ItemStack[] slots = new ItemStack[slotCount];
		Arrays.fill(slots, ItemStack.EMPTY);
		var ops = registries.createSerializationContext(NbtOps.INSTANCE);
		for (int i = 0; i < itemCount; i++) {
			int slot = in.readInt();
			int length = in.readInt();
			if (slot < 0 || slot >= slotCount || length < 0 || length > maxBytes) throw new IOException("Bad item entry");
			byte[] item = new byte[length];
			in.readFully(item);
			// Bounded quota instead of PROTOCOL.md's unlimitedHeap(): the bytes are gzip from an untrusted server.
			CompoundTag tag = NbtIo.readCompressed(new ByteArrayInputStream(item), NbtAccounter.create(16L * 1024 * 1024));
			slots[slot] = ItemStack.CODEC.parse(ops, tag)
					.resultOrPartial(err -> LOGGER.warn("Could not decode item in vault {} slot {}: {}", page, slot, err))
					.orElse(ItemStack.EMPTY);
		}
		pages.put(page, slots);
	}
}
