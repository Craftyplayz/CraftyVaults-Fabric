package dev.craftyplayz.craftyvaults;

import static dev.craftyplayz.craftyvaults.CraftyVaultsClient.*;

import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;

/**
 * Auto-replace rules for the 4 panel spots: "refill when empty" (food, rockets) and "replace when full"
 * (bulk filling). Runs on the client: it already mirrors every vault page, so it picks the next box
 * itself and asks the server to open it in the same spot (OPEN_SHULKER with a target panel).
 */
final class PanelRules {
	static final int REFILL = 1, FILL = 2;
	static final int BY_NAME = 0, BY_COLOR = 1, BY_ITEM = 2;
	/** Ticks to wait for the server's PANEL reply before trying again. */
	private static final int PENDING_TICKS = 100;

	/** {@code page}: the vault page the rule was set from; replacements come only from that page. */
	record Rule(int mode, int match, int page, String value) {}

	private static final Rule[] rules = new Rule[PANELS];
	private static final int[] pending = new int[PANELS];
	private static final boolean[] keepFocus = new boolean[PANELS];
	/** Fill ruled spots that have no box once per editor open, after the saved panels reopened. */
	private static boolean fillEmptySpots;

	private PanelRules() {}

	static Rule get(int p) {
		return rules[p];
	}

	static void set(int p, Rule r) {
		rules[p] = r;
		VaultNames.setRule(p, r == null ? null : r.mode() + "|" + r.match() + "|" + r.page() + "|" + r.value());
	}

	static void editorOpened() {
		for (int p = 0; p < PANELS; p++) {
			rules[p] = parse(VaultNames.rule(p));
			pending[p] = 0;
		}
		fillEmptySpots = true;
	}

	/** A PANEL reply for spot {@code p} is on its way: leave the spot alone until it arrives. */
	static void expect(int p) {
		pending[p] = PENDING_TICKS;
	}

	static void panelOpened(int p) {
		pending[p] = 0;
		if (keepFocus[p]) {
			// The server kept the shift-click focus on this spot; mirror it (PANEL_CLOSED moved ours to the page).
			focusArea = AREA_PANEL;
			focusIndex = p;
			keepFocus[p] = false;
		}
	}

	private static Rule parse(String s) {
		if (s == null) return null;
		String[] ps = s.split("\\|", 4);
		if (ps.length != 4) return null;
		try {
			int mode = Integer.parseInt(ps[0]), match = Integer.parseInt(ps[1]), page = Integer.parseInt(ps[2]);
			if ((mode == REFILL || mode == FILL) && match >= BY_NAME && match <= BY_ITEM && page >= 1) return new Rule(mode, match, page, ps[3]);
		} catch (NumberFormatException ignored) {
			// hand-edited file: no rule
		}
		return null;
	}

	static void tick() {
		if (!infoReceived || !restoreDone()) return;
		for (int i = 1; i <= pageCount; i++) if (!pages.containsKey(i)) return; // search needs every page
		for (int p = 0; p < PANELS; p++) {
			Rule r = rules[p];
			if (r == null) continue;
			if (pending[p] > 0) {
				pending[p]--;
				continue;
			}
			Panel panel = panels[p];
			boolean replace = panel == null ? fillEmptySpots : r.mode() == REFILL ? isEmpty(panel.items()) : isFull(panel.items());
			if (!replace) continue;
			Addr next = next(r);
			if (next == null && r.mode() == FILL && canCraft()) {
				Addr slot = emptyVaultSlot(r.page());
				if (slot != null) {
					request(p);
					craftShulkerIn(slot, p);
				}
			} else if (next != null) {
				request(p);
				openShulkerIn(next, p);
			}
		}
		fillEmptySpots = false;
	}

	private static void request(int p) {
		pending[p] = PENDING_TICKS;
		keepFocus[p] = focusArea == AREA_PANEL && focusIndex == p;
	}

	/** Builds a rule from the box open in spot {@code p}; null when that match has no value (BY_ITEM on an empty box). */
	static Rule from(int p, int mode, int match) {
		Panel panel = panels[p];
		if (panel == null) return null;
		ItemStack box = vaultItem(panel.page(), panel.slot());
		if (box.isEmpty()) return null;
		String value = switch (match) {
			case BY_NAME -> box.getHoverName().getString();
			case BY_COLOR -> id(box.getItem());
			default -> {
				for (ItemStack s : panel.items()) if (!s.isEmpty()) yield id(s.getItem());
				yield null;
			}
		};
		return value == null ? null : new Rule(mode, match, panel.page(), value);
	}

	/** First matching box on the rule's vault page (slot order), skipping boxes open in any panel. */
	static Addr next(Rule r) {
		ItemStack[] items = r.page() <= pageCount ? pages.get(r.page()) : null;
		if (items == null) return null;
		for (int s = 0; s < items.length; s++) {
			if (!isNav(s, rows * 9) && !isOpen(r.page(), s) && matches(r, items[s])) return new Addr(AREA_VAULT, r.page(), s);
		}
		return null;
	}

	/** Matching boxes left on the rule's vault page (shown in the panel title). */
	static int remaining(Rule r) {
		ItemStack[] items = r.page() <= pageCount ? pages.get(r.page()) : null;
		if (items == null) return 0;
		int n = 0;
		for (int s = 0; s < items.length; s++) if (!isNav(s, rows * 9) && !isOpen(r.page(), s) && matches(r, items[s])) n++;
		return n;
	}

	static boolean matches(Rule r, ItemStack s) {
		if (s.getCount() != 1 || !(Block.byItem(s.getItem()) instanceof ShulkerBoxBlock)) return false;
		List<ItemStack> in = contents(s);
		boolean same = switch (r.match()) {
			case BY_NAME -> s.getHoverName().getString().equals(r.value());
			case BY_COLOR -> id(s.getItem()).equals(r.value());
			// An empty box takes any item when bulk filling.
			default -> in.isEmpty() ? r.mode() == FILL : in.stream().anyMatch(i -> id(i.getItem()).equals(r.value()));
		};
		if (!same) return false;
		return r.mode() == REFILL ? !in.isEmpty() : in.size() < PANEL_SLOTS || in.stream().anyMatch(i -> i.getCount() < i.getMaxStackSize());
	}

	static boolean isEmpty(ItemStack[] items) {
		for (ItemStack s : items) if (!s.isEmpty()) return false;
		return true;
	}

	/** Every slot holds a full stack: one more shift-click can't fit anything. */
	static boolean isFull(ItemStack[] items) {
		for (ItemStack s : items) if (s.isEmpty() || s.getCount() < s.getMaxStackSize()) return false;
		return true;
	}

	/** The server crafts only with the crafting station permission, from 2 shells and a chest in the vault. */
	static boolean canCraft() {
		return (stationMask & 1) != 0 && vaultCount(Items.SHULKER_SHELL) >= 2 && vaultCount(Items.CHEST) >= 1;
	}

	private static int vaultCount(Item item) {
		int n = 0, size = rows * 9;
		for (int page = 1; page <= pageCount; page++) {
			ItemStack[] items = pages.get(page);
			if (items == null) continue;
			for (int s = 0; s < items.length; s++) if (!isNav(s, size) && items[s].is(item)) n += items[s].getCount();
		}
		return n;
	}

	/** An empty slot on vault page {@code page}, where a crafted box goes (it stays in the rule's vault). */
	private static Addr emptyVaultSlot(int page) {
		ItemStack[] items = page <= pageCount ? pages.get(page) : null;
		if (items == null) return null;
		for (int s = 0; s < items.length; s++) if (!isNav(s, rows * 9) && items[s].isEmpty()) return new Addr(AREA_VAULT, page, s);
		return null;
	}

	private static boolean isNav(int slot, int size) {
		return slot == size - 9 || slot == size - 1;
	}

	private static boolean isOpen(int page, int slot) {
		for (Panel p : panels) if (p != null && p.page() == page && p.slot() == slot) return true;
		return false;
	}

	static ItemStack vaultItem(int page, int slot) {
		ItemStack[] items = pages.get(page);
		return items != null && slot >= 0 && slot < items.length ? items[slot] : ItemStack.EMPTY;
	}

	private static List<ItemStack> contents(ItemStack box) {
		ItemContainerContents c = box.get(DataComponents.CONTAINER);
		return c == null ? List.of() : c.nonEmptyItemCopyStream().toList();
	}

	static String id(Item item) {
		return BuiltInRegistries.ITEM.getKey(item).toString();
	}
}
