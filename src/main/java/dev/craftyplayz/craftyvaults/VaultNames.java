package dev.craftyplayz.craftyvaults;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/** Client-side vault names, per server, stored in config/craftyvaults-names.properties. */
final class VaultNames {
	static final int MAX_LENGTH = 32;
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("craftyvaults-names.properties");
	private static Properties names;

	private VaultNames() {}

	static String get(int page) {
		String name = load().getProperty(key(page));
		return name != null ? name : "Vault " + page;
	}

	/** Blank resets to the default "Vault N". */
	static void set(int page, String name) {
		String trimmed = name.strip();
		if (trimmed.isEmpty()) load().remove(key(page));
		else load().setProperty(key(page), trimmed);
		try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
			names.store(w, "CraftyVaults vault names: <server address>.<page>=<name>");
		} catch (IOException e) {
			CraftyVaultsClient.LOGGER.warn("Could not save vault names to {}", FILE, e);
		}
	}

	private static String key(int page) {
		var server = Minecraft.getInstance().getCurrentServer();
		return (server != null ? server.ip : "singleplayer") + "." + page;
	}

	private static Properties load() {
		if (names == null) {
			names = new Properties();
			if (Files.exists(FILE)) {
				try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
					names.load(r);
				} catch (IOException e) {
					CraftyVaultsClient.LOGGER.warn("Could not read vault names from {}", FILE, e);
				}
			}
		}
		return names;
	}
}
