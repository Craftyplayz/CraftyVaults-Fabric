package dev.craftyplayz.craftyvaults;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
		save();
	}

	/** Shulker panels open when the editor last closed: {page, slot, panel} (panel -1 = first free, older files). */
	static List<int[]> openPanels() {
		List<int[]> out = new ArrayList<>();
		String v = load().getProperty(key("open"));
		if (v == null || v.isBlank()) return out;
		for (String part : v.split(";")) {
			String[] ps = part.split(":");
			try {
				if (ps.length == 2 || ps.length == 3) {
					out.add(new int[] {Integer.parseInt(ps[0]), Integer.parseInt(ps[1]), ps.length == 3 ? Integer.parseInt(ps[2]) : -1});
				}
			} catch (NumberFormatException ignored) {
				// hand-edited file: skip the bad entry
			}
		}
		return out;
	}

	/** Auto-replace rule of panel spot {@code p} as "mode|match|value", or null. */
	static String rule(int p) {
		return load().getProperty(key("rule." + p));
	}

	static void setRule(int p, String rule) {
		if (rule == null) load().remove(key("rule." + p));
		else load().setProperty(key("rule." + p), rule);
		save();
	}

	static void saveOpenPanels(List<int[]> panels) {
		StringBuilder sb = new StringBuilder();
		for (int[] p : panels) sb.append(sb.isEmpty() ? "" : ";").append(p[0]).append(':').append(p[1]).append(':').append(p[2]);
		if (sb.isEmpty()) load().remove(key("open"));
		else load().setProperty(key("open"), sb.toString());
		save();
	}

	private static String key(int page) {
		return key(String.valueOf(page));
	}

	private static void save() {
		try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
			names.store(w, "CraftyVaults client settings: <server address>.<page>=<vault name>, <server address>.open=<page:slot:panel;...>, <server address>.rule.<panel>=<mode|match|value>");
		} catch (IOException e) {
			CraftyVaultsClient.LOGGER.warn("Could not save {}", FILE, e);
		}
	}

	private static String key(String suffix) {
		var server = Minecraft.getInstance().getCurrentServer();
		return (server != null ? server.ip : "singleplayer") + "." + suffix;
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
