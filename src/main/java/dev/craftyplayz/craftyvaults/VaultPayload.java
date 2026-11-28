package dev.craftyplayz.craftyvaults;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Raw bytes on {@code craftyvaults:main}; the inner format (see PROTOCOL.md) is handled with DataInput/DataOutput. */
public record VaultPayload(byte[] data) implements CustomPacketPayload {
	public static final Type<VaultPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftyvaults", "main"));
	public static final StreamCodec<RegistryFriendlyByteBuf, VaultPayload> CODEC = StreamCodec.of(
			(buf, payload) -> buf.writeBytes(payload.data),
			buf -> {
				byte[] data = new byte[buf.readableBytes()];
				buf.readBytes(data);
				return new VaultPayload(data);
			});

	@Override
	public Type<VaultPayload> type() {
		return TYPE;
	}
}
