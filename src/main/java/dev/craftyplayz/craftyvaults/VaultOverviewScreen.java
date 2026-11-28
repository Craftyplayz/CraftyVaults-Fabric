package dev.craftyplayz.craftyvaults;

import static dev.craftyplayz.craftyvaults.CraftyVaultsClient.*;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;

/**
 * All vault pages, open shulker panels and the player inventory in one editor (PROTOCOL.md v2).
 * Boxes are drawn with the vanilla chest/shulker GUI textures (so resource packs restyle them),
 * laid out in texture pixels and scaled by a whole number of screen pixels so everything stays
 * sharp. Every click goes to the server; nothing is predicted.
 */
public class VaultOverviewScreen extends Screen {
	private static final Identifier CHEST = Identifier.withDefaultNamespace("textures/gui/container/generic_54.png");
	private static final Identifier SHULKER = Identifier.withDefaultNamespace("textures/gui/container/shulker_box.png");
	private static final Identifier CRAFTING = Identifier.withDefaultNamespace("textures/gui/container/crafting_table.png");
	private static final Identifier CUTTER = Identifier.withDefaultNamespace("textures/gui/container/stonecutter.png");
	private static final Identifier RECIPE = Identifier.withDefaultNamespace("container/stonecutter/recipe");
	private static final Identifier RECIPE_SELECTED = Identifier.withDefaultNamespace("container/stonecutter/recipe_selected");
	private static final Identifier RECIPE_HIGHLIGHTED = Identifier.withDefaultNamespace("container/stonecutter/recipe_highlighted");
	private static final Identifier SCROLLER = Identifier.withDefaultNamespace("container/stonecutter/scroller");
	private static final Identifier SCROLLER_DISABLED = Identifier.withDefaultNamespace("container/stonecutter/scroller_disabled");
	private static final int S = 18, BOX_W = 176, GAP = 2, MARGIN = 4, HEADER = 12;
	/** Top-left of the first slot background inside a chest/shulker texture. */
	private static final int SLOT_X = 7, SLOT_Y = 17;
	private static final int COLS = 5, VISIBLE_ROWS = 3, SCROLLBAR_W = 4;
	private static final int GRID_W = COLS * BOX_W + (COLS - 1) * GAP; // 888
	/** COMPACT layout station sidebar: one slot column left of the vault grid. */
	private static final int RAIL_W = S + 4;
	/** Panel box: shulker texture rows 0-71 plus its 7px bottom border. Inline station boxes have the same height. */
	private static final int PANEL_H = 71 + 7;
	/** WIDE layout side columns (stations top to bottom): 0, 2, 7 are inline boxes, the rest launcher bars. */
	private static final int[] LEFT = {0, 2, 3, 4}, RIGHT = {7, 1, 5, 6};
	private static final int BAR_H = 22, COL_GAP = 4;
	/** Inventory box: shulker texture top border (4px) plus its inventory section (y 71-166). */
	private static final int INV_H = 4 + 95, INV_LABEL_Y = 5, INV_SLOT_Y = 16, HOTBAR_Y = 74;
	private static final int VAULT_TOP = MARGIN + HEADER;
	/** Bottom-row column of each panel: 1 and 0 left of the inventory (column 2), 2 and 3 right. */
	private static final int[] PANEL_COLUMN = {1, 0, 3, 4};
	private static final int INV_COLUMN = 2;
	private static final int[] PANEL_COLORS = {0xFFFFAA00, 0xFF55FFFF, 0xFFFF55FF, 0xFF55FF55};
	private static final int TITLE_COLOR = 0xFF404040, FOCUS_COLOR = 0xB0FFFFFF;
	/** Sidebar stations, indexed as in PROTOCOL.md OPEN_STATION. */
	private static final ItemStack[] STATION_ICONS = {
		new ItemStack(Items.CRAFTING_TABLE), new ItemStack(Items.ANVIL), new ItemStack(Items.STONECUTTER),
		new ItemStack(Items.SMITHING_TABLE), new ItemStack(Items.GRINDSTONE), new ItemStack(Items.LOOM),
		new ItemStack(Items.CARTOGRAPHY_TABLE), new ItemStack(Items.ENDER_CHEST)
	};

	/** A drawn slot (background top-left, virtual coordinates); nav slots are drawn but never clickable. */
	private record Slot(Addr addr, int x, int y, boolean nav) {}

	/** A WIDE layout side-column entry (top-left, virtual coordinates). */
	private record Side(int station, int x, int y) {}

	private boolean wide; // current layout, see layout()
	private int cutterRow; // first visible stonecutter recipe row
	private double scroll;
	private int mouseX, mouseY; // last real mouse position, for key presses over a slot
	private LinkedHashSet<Addr> drag; // slots covered by the current cursor-item drag
	private int dragButton;
	private LinkedHashSet<Addr> shiftDrag; // slots already shift-clicked during a Shift+drag
	private ItemStack lastQuickMoved = ItemStack.EMPTY; // item from the last plain Shift+click, for Shift+double-click
	private int renaming; // page whose title is being edited, 0 = none
	private String renameText = "";
	/** Auto-replace popup above a panel: header row, then Off / Refill / Replace-when-full, then the 3 match rows. */
	private static final int POP_ROW = 11, POP_ROWS = 7, POP_H = 6 + POP_ROWS * POP_ROW;
	private int ruleSpot = -1; // panel spot whose rule popup is open, -1 = none
	private int ruleMode, ruleMatch; // popup selection: mode 0 off / REFILL / FILL, match BY_*

	public VaultOverviewScreen() {
		super(Component.literal("CraftyVaults"));
	}

	// ---- layout (virtual coordinates = texture pixels) ----

	private static int rows() {
		return infoReceived ? CraftyVaultsClient.rows : 6;
	}

	private static int pageH() {
		return SLOT_Y + rows() * S + 7;
	}

	private static int vaultH() {
		return VISIBLE_ROWS * pageH() + (VISIBLE_ROWS - 1) * GAP;
	}

	private static int bottomTop() {
		return VAULT_TOP + vaultH() + 4;
	}

	private static boolean has(int station) {
		return (stationMask & (1 << station)) != 0;
	}

	private static boolean inline(int station) {
		return station == 0 || station == 2 || station == 7;
	}

	private static int sideH(int station) {
		return inline(station) ? PANEL_H : BAR_H;
	}

	private static int columnH(int[] stations) {
		int h = -COL_GAP;
		for (int st : stations) if (has(st)) h += sideH(st) + COL_GAP;
		return Math.max(0, h);
	}

	private int gridX() {
		return MARGIN + (!wide ? RAIL_W : columnH(LEFT) > 0 ? BOX_W + COL_GAP : 0);
	}

	private int rightX() {
		return gridX() + GRID_W + 3 + SCROLLBAR_W + COL_GAP;
	}

	private int virtualW() {
		return wide && columnH(RIGHT) > 0 ? rightX() + BOX_W + MARGIN : gridX() + GRID_W + 3 + SCROLLBAR_W + MARGIN;
	}

	private int virtualH() {
		return Math.max(bottomTop() + INV_H, wide ? VAULT_TOP + Math.max(columnH(LEFT), columnH(RIGHT)) : 0) + MARGIN;
	}

	/** WIDE side columns (stations without permission are skipped, so the column closes up); empty in COMPACT. */
	private List<Side> sides() {
		List<Side> out = new ArrayList<>();
		if (!wide) return out;
		for (int[] col : new int[][] {LEFT, RIGHT}) {
			int x = col == LEFT ? MARGIN : rightX(), y = VAULT_TOP;
			for (int st : col) {
				if (!has(st)) continue;
				out.add(new Side(st, x, y));
				y += sideH(st) + COL_GAP;
			}
		}
		return out;
	}

	private Side side(int station) {
		for (Side s : sides()) if (s.station() == station) return s;
		return null;
	}

	private int columnX(int column) {
		return gridX() + column * (BOX_W + GAP);
	}

	private static int maxScroll() {
		int pageRows = (pageCount + COLS - 1) / COLS;
		return Math.max(0, pageRows * (pageH() + GAP) - GAP - vaultH());
	}

	/** GUI units per virtual pixel: a whole number of screen pixels when the window is big enough. */
	private float scale() {
		Window win = minecraft.getWindow();
		int w = virtualW(), h = virtualH();
		int k = Math.min(win.getWidth() / w, win.getHeight() / h);
		return k >= 1 ? (float) k / win.getGuiScale() : Math.min(width / (float) w, height / (float) h);
	}

	/** Picks WIDE or COMPACT, whichever gets the larger scale (WIDE on a tie). Call at the start of every frame/input. */
	private void layout() {
		wide = false;
		float compact = scale();
		wide = true;
		wide = scale() >= compact;
	}

	/** Centred, snapped to a whole screen pixel so the integer scale stays sharp. */
	private float originX() {
		Window win = minecraft.getWindow();
		return Math.round((win.getWidth() - virtualW() * scale() * win.getGuiScale()) / 2) / (float) win.getGuiScale();
	}

	private float originY() {
		Window win = minecraft.getWindow();
		return Math.round((win.getHeight() - virtualH() * scale() * win.getGuiScale()) / 2) / (float) win.getGuiScale();
	}

	private double vx(double realX) {
		return (realX - originX()) / scale();
	}

	private double vy(double realY) {
		return (realY - originY()) / scale();
	}

	private int pageX(int i) {
		return columnX(i % COLS);
	}

	private int pageY(int i) {
		return VAULT_TOP - (int) scroll + (i / COLS) * (pageH() + GAP);
	}

	private static boolean inVaultView(double y) {
		return y >= VAULT_TOP && y < VAULT_TOP + vaultH();
	}

	private boolean pageVisible(int i) {
		int y = pageY(i);
		return y + pageH() > VAULT_TOP && y < VAULT_TOP + vaultH();
	}

	private List<Slot> slots() {
		List<Slot> out = new ArrayList<>();
		int size = rows() * 9;
		for (int i = 0; i < pageCount; i++) {
			int page = i + 1, x = pageX(i) + SLOT_X, y = pageY(i) + SLOT_Y;
			if (pages.get(page) == null || !pageVisible(i)) continue;
			for (int s = 0; s < size; s++) {
				out.add(new Slot(new Addr(AREA_VAULT, page, s), x + (s % 9) * S, y + (s / 9) * S, s == size - 9 || s == size - 1));
			}
		}
		int top = bottomTop();
		for (int p = 0; p < PANELS; p++) {
			if (panels[p] == null) continue;
			int x = columnX(PANEL_COLUMN[p]) + SLOT_X, y = top + SLOT_Y;
			for (int s = 0; s < PANEL_SLOTS; s++) out.add(new Slot(new Addr(AREA_PANEL, p, s), x + (s % 9) * S, y + (s / 9) * S, false));
		}
		int x = columnX(INV_COLUMN) + SLOT_X;
		for (int s = 9; s < 36; s++) out.add(new Slot(new Addr(AREA_PLAYER, 0, s), x + (s % 9) * S, top + INV_SLOT_Y + (s / 9 - 1) * S, false));
		for (int s = 0; s < 9; s++) out.add(new Slot(new Addr(AREA_PLAYER, 0, s), x + s * S, top + HOTBAR_Y, false));
		// Inline stations, at their vanilla texture positions (item position minus 1)
		for (Side sd : sides()) {
			int bx = sd.x(), by = sd.y();
			switch (sd.station()) {
				case 0 -> {
					for (int s = 0; s < 9; s++) out.add(new Slot(new Addr(AREA_CRAFT, 0, s), bx + 29 + (s % 3) * S, by + 16 + (s / 3) * S, false));
					out.add(new Slot(new Addr(AREA_CRAFT, 0, 9), bx + 123, by + 34, false));
				}
				case 2 -> {
					out.add(new Slot(new Addr(AREA_STONECUTTER, 0, 0), bx + 19, by + 32, false));
					out.add(new Slot(new Addr(AREA_STONECUTTER, 0, 1), bx + 142, by + 32, false));
				}
				case 7 -> {
					for (int s = 0; s < ender.length; s++) out.add(new Slot(new Addr(AREA_ENDER, 0, s), bx + SLOT_X + (s % 9) * S, by + SLOT_Y + (s / 9) * S, false));
				}
				default -> { }
			}
		}
		return out;
	}

	/** Result slots only take PICKUP, QUICK_MOVE and THROW: never part of drags, Alt-wheel or move-all. */
	private static boolean isResult(Addr a) {
		return a.area() == AREA_CRAFT && a.slot() == 9 || a.area() == AREA_STONECUTTER && a.slot() == 1;
	}

	/** Absolute index of the stonecutter recipe button at x/y, or -1. */
	private int recipeAt(double x, double y) {
		Side c = side(2);
		if (c == null) return -1;
		int col = (int) Math.floor((x - c.x() - 52) / 16), row = (int) Math.floor((y - c.y() - 15) / 18);
		int i = (cutterRow + row) * 4 + col;
		return col >= 0 && col < 4 && row >= 0 && row < 3 && i < stonecutterRecipes.size() ? i : -1;
	}

	private static int maxCutterRow() {
		return Math.max(0, (stonecutterRecipes.size() + 3) / 4 - 3);
	}

	private Slot slotAt(double x, double y) {
		for (Slot s : slots()) {
			if (!s.nav() && x >= s.x() && x < s.x() + S && y >= s.y() && y < s.y() + S
					&& (s.addr().area() != AREA_VAULT || inVaultView(y))) return s;
		}
		return null;
	}

	/** Page whose title strip (above the slots) is at x/y, or 0. */
	private int titleAt(double x, double y) {
		if (!inVaultView(y)) return 0;
		for (int i = 0; i < pageCount; i++) {
			int px = pageX(i), py = pageY(i);
			if (x >= px && x < px + BOX_W && y >= py && y < py + SLOT_Y) return i + 1;
		}
		return 0;
	}

	/** Panel spot whose title strip is at x/y (open panels only), or -1. */
	private int panelTitleAt(double x, double y) {
		for (int p = 0; p < PANELS; p++) if (panels[p] != null && inBox(x, y, columnX(PANEL_COLUMN[p]), bottomTop(), SLOT_Y)) return p;
		return -1;
	}

	/** Empty panel spot that still has an auto-replace rule (drawn as an outline) at x/y, or -1. */
	private int ruleOutlineAt(double x, double y) {
		for (int p = 0; p < PANELS; p++) {
			if (panels[p] == null && PanelRules.get(p) != null && inBox(x, y, columnX(PANEL_COLUMN[p]), bottomTop(), PANEL_H)) return p;
		}
		return -1;
	}

	private int popupY() {
		return bottomTop() - POP_H - 2;
	}

	/** Rule popup row at x/y (0 header, 1-3 modes, 4-6 matches), -1 inside but between rows, -2 outside or closed. */
	private int popupRow(double x, double y) {
		if (ruleSpot < 0 || !inBox(x, y, columnX(PANEL_COLUMN[ruleSpot]), popupY(), POP_H)) return -2;
		int r = (int) Math.floor((y - popupY() - 3) / POP_ROW);
		return r >= 0 && r < POP_ROWS ? r : -1;
	}

	/** Popup text for match row {@code match}, or null when the open box gives it no value (BY_ITEM on an empty box). */
	private static String matchLabel(int spot, int match) {
		Panel panel = panels[spot];
		ItemStack box = panel == null ? ItemStack.EMPTY : PanelRules.vaultItem(panel.page(), panel.slot());
		if (box.isEmpty()) return null;
		return switch (match) {
			case PanelRules.BY_NAME -> "Same name: " + box.getHoverName().getString();
			case PanelRules.BY_COLOR -> "Same color: " + new ItemStack(box.getItem()).getHoverName().getString();
			default -> {
				for (ItemStack s : panel.items()) if (!s.isEmpty()) yield "Has item: " + new ItemStack(s.getItem()).getHoverName().getString();
				yield null;
			}
		};
	}

	private static String badge(PanelRules.Rule r) {
		return (r.mode() == PanelRules.REFILL ? "↻" : "⇩") + PanelRules.remaining(r);
	}

	/** Inside a drawn box (vault area, inventory, open panel, side column): a click there is not OUTSIDE. */
	private boolean insideBox(double x, double y) {
		if (x >= gridX() && x < gridX() + GRID_W && inVaultView(y)) return true;
		int top = bottomTop();
		if (inBox(x, y, columnX(INV_COLUMN), top, INV_H)) return true;
		for (int p = 0; p < PANELS; p++) {
			if ((panels[p] != null || PanelRules.get(p) != null) && inBox(x, y, columnX(PANEL_COLUMN[p]), top, PANEL_H)) return true;
		}
		for (Side sd : sides()) if (inBox(x, y, sd.x(), sd.y(), sideH(sd.station()))) return true;
		return false;
	}

	private static boolean inBox(double x, double y, int bx, int by, int h) {
		return x >= bx && x < bx + BOX_W && y >= by && y < by + h;
	}

	private ItemStack stackAt(Addr a) {
		if (a.area() == AREA_PLAYER) return minecraft.player != null ? minecraft.player.getInventory().getItem(a.slot()) : ItemStack.EMPTY;
		ItemStack[] items = switch (a.area()) {
			case AREA_VAULT -> pages.get(a.index());
			case AREA_PANEL -> panels[a.index()] != null ? panels[a.index()].items() : null;
			default -> station(a.area());
		};
		return items != null && a.slot() < items.length ? items[a.slot()] : ItemStack.EMPTY;
	}

	private ItemStack carried() {
		return minecraft.player != null ? minecraft.player.inventoryMenu.getCarried() : ItemStack.EMPTY;
	}

	// ---- rendering ----

	private void blit(GuiGraphicsExtractor g, Identifier tex, int x, int y, int v, int w, int h) {
		g.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0, v, w, h, 256, 256);
	}

	/** Stations the player may open, in sidebar order (top to bottom). */
	private static List<Integer> railStations() {
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < STATION_ICONS.length; i++) if ((stationMask & (1 << i)) != 0) out.add(i);
		return out;
	}

	private static int railY(int row) {
		return VAULT_TOP + row * (S + 2);
	}

	/** Station whose rail icon (COMPACT) or launcher bar (WIDE) is under x/y, or -1. */
	private int stationAt(double x, double y) {
		if (wide) {
			for (Side sd : sides()) if (!inline(sd.station()) && inBox(x, y, sd.x(), sd.y(), BAR_H)) return sd.station();
			return -1;
		}
		if (x < MARGIN || x >= MARGIN + S) return -1;
		List<Integer> rail = railStations();
		for (int r = 0; r < rail.size(); r++) if (y >= railY(r) && y < railY(r) + S) return rail.get(r);
		return -1;
	}

	private String title(int page) {
		if (page == renaming) return renameText + ((System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
		return VaultNames.get(page);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int realX, int realY, float partialTick) {
		super.extractRenderState(g, realX, realY, partialTick);
		layout();
		mouseX = realX;
		mouseY = realY;
		scroll = Math.clamp(scroll, 0, maxScroll());
		cutterRow = Math.clamp(cutterRow, 0, maxCutterRow());
		int gridX = gridX();
		double mx = vx(realX), my = vy(realY);
		float scale = scale();

		g.pose().pushMatrix();
		g.pose().translate(originX(), originY());
		g.pose().scale(scale, scale);

		g.centeredText(font, title, gridX + GRID_W / 2, MARGIN + 1, 0xFFFFFFFF);
		int vaultH = vaultH(), top = bottomTop(), pageH = pageH(), rows = rows();

		// Vault pages (chest texture: header + rows, then its bottom border)
		g.enableScissor(gridX - 1, VAULT_TOP - 1, gridX + GRID_W + 1, VAULT_TOP + vaultH + 1);
		for (int i = 0; i < pageCount; i++) {
			if (!pageVisible(i)) continue;
			int x = pageX(i), y = pageY(i), page = i + 1;
			blit(g, CHEST, x, y, 0, BOX_W, SLOT_Y + rows * S);
			blit(g, CHEST, x, y + SLOT_Y + rows * S, 215, BOX_W, 7);
			g.text(font, font.plainSubstrByWidth(title(page), BOX_W - 16), x + 8, y + 6, TITLE_COLOR, false);
			if (pages.get(page) == null) g.centeredText(font, "Loading…", x + BOX_W / 2, y + pageH / 2 - 4, 0xFFFFFFFF);
			if (focusArea == AREA_VAULT && focusIndex == page) g.outline(x - 1, y - 1, BOX_W + 2, pageH + 2, FOCUS_COLOR);
		}
		if (versionMismatch || !infoReceived || pageCount == 0) {
			String msg = versionMismatch ? "Server uses a different CraftyVaults version" : infoReceived ? "No vault pages" : "Loading…";
			g.centeredText(font, msg, gridX + GRID_W / 2, VAULT_TOP + vaultH / 2 - 4, 0xFFFFFFFF);
		}
		g.disableScissor();
		int maxScroll = maxScroll();
		if (maxScroll > 0) {
			int sx = gridX + GRID_W + 3, content = vaultH + maxScroll;
			int thumbH = Math.max(16, vaultH * vaultH / content);
			int thumbY = VAULT_TOP + (int) ((vaultH - thumbH) * scroll / maxScroll);
			g.fill(sx, VAULT_TOP, sx + SCROLLBAR_W, VAULT_TOP + vaultH, 0x80000000);
			g.fill(sx, thumbY, sx + SCROLLBAR_W, thumbY + thumbH, 0xFFC6C6C6);
		}

		// COMPACT station sidebar: slot backgrounds from the chest texture, with the station's item
		List<Integer> rail = wide ? List.of() : railStations();
		int hoveredStation = stationAt(mx, my);
		for (int r = 0; r < rail.size(); r++) {
			int y = railY(r);
			g.blit(RenderPipelines.GUI_TEXTURED, CHEST, MARGIN, y, SLOT_X, SLOT_Y, S, S, 256, 256);
			g.item(STATION_ICONS[rail.get(r)], MARGIN + 1, y + 1);
			if (rail.get(r) == hoveredStation) g.fill(MARGIN + 1, y + 1, MARGIN + S - 1, y + S - 1, 0x80FFFFFF);
		}

		// WIDE side columns: launcher bars (chest header strip + bottom border) and inline station boxes
		int hoveredRecipe = recipeAt(mx, my);
		for (Side sd : sides()) {
			int x = sd.x(), y = sd.y(), st = sd.station();
			if (!inline(st)) {
				blit(g, CHEST, x, y, 0, BOX_W, BAR_H - 7);
				blit(g, CHEST, x, y + BAR_H - 7, 215, BOX_W, 7);
				g.blit(RenderPipelines.GUI_TEXTURED, CHEST, x + 4, y + 2, SLOT_X, SLOT_Y, S, S, 256, 256);
				g.item(STATION_ICONS[st], x + 5, y + 3);
				g.text(font, STATION_ICONS[st].getHoverName(), x + 27, y + 7, TITLE_COLOR, false);
				if (st == hoveredStation) g.fill(x + 3, y + 3, x + BOX_W - 3, y + BAR_H - 3, 0x40FFFFFF);
				continue;
			}
			// Station part of each texture (rows 0-70) plus its 7px bottom border
			Identifier tex = st == 0 ? CRAFTING : st == 2 ? CUTTER : CHEST;
			blit(g, tex, x, y, 0, BOX_W, PANEL_H - 7);
			blit(g, tex, x, y + PANEL_H - 7, st == 7 ? 215 : 159, BOX_W, 7);
			String key = st == 0 ? "container.crafting" : st == 2 ? "container.stonecutter" : "container.enderchest";
			g.text(font, Component.translatable(key), x + 8, y + 6, TITLE_COLOR, false);
			if (st == 7 && focusArea == AREA_ENDER) g.outline(x - 1, y - 1, BOX_W + 2, PANEL_H + 2, FOCUS_COLOR);
			if (st == 2) {
				List<ItemStack> recipes = stonecutterRecipes;
				for (int i = 0; i < 12 && cutterRow * 4 + i < recipes.size(); i++) {
					int idx = cutterRow * 4 + i, bx = x + 52 + (i % 4) * 16, by = y + 15 + (i / 4) * 18;
					Identifier sprite = idx == stonecutterSelected ? RECIPE_SELECTED : idx == hoveredRecipe ? RECIPE_HIGHLIGHTED : RECIPE;
					g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, bx, by, 16, 18);
					g.item(recipes.get(idx), bx, by + 1);
				}
				int maxRow = maxCutterRow();
				g.blitSprite(RenderPipelines.GUI_TEXTURED, maxRow > 0 ? SCROLLER : SCROLLER_DISABLED,
						x + 119, y + 15 + (maxRow > 0 ? 41 * cutterRow / maxRow : 0), 12, 15);
			}
		}

		// Bottom row: inventory and open shulker panels (shulker texture)
		int invX = columnX(INV_COLUMN);
		blit(g, SHULKER, invX, top, 0, BOX_W, 4);
		blit(g, SHULKER, invX, top + 4, 71, BOX_W, 95);
		g.text(font, "Inventory", invX + 8, top + INV_LABEL_Y, TITLE_COLOR, false);
		for (int p = 0; p < PANELS; p++) {
			Panel panel = panels[p];
			PanelRules.Rule rule = PanelRules.get(p);
			if (panel == null && rule != null) {
				// Ruled spot with no box: an outline so the rule stays visible and can be cleared.
				int x = columnX(PANEL_COLUMN[p]);
				g.fill(x, top, x + BOX_W, top + PANEL_H, 0x60000000);
				g.outline(x, top, BOX_W, PANEL_H, PANEL_COLORS[p]);
				g.centeredText(font, badge(rule) + " " + (rule.match() == PanelRules.BY_NAME ? rule.value() : "auto-replace"), x + BOX_W / 2, top + 22, 0xFFFFFFFF);
				g.centeredText(font, font.plainSubstrByWidth("No box left in " + VaultNames.get(rule.page()), BOX_W - 8), x + BOX_W / 2, top + 36, 0xFFBBBBBB);
				g.centeredText(font, "Right-click to clear rule", x + BOX_W / 2, top + 48, 0xFFBBBBBB);
			}
			if (panel == null) continue;
			int x = columnX(PANEL_COLUMN[p]);
			blit(g, SHULKER, x, top, 0, BOX_W, 71);
			blit(g, SHULKER, x, top + 71, 159, BOX_W, 7);
			g.outline(x, top, BOX_W, PANEL_H, PANEL_COLORS[p]);
			g.outline(x + 1, top + 1, BOX_W - 2, PANEL_H - 2, PANEL_COLORS[p]);
			if (focusArea == AREA_PANEL && focusIndex == p) g.outline(x - 1, top - 1, BOX_W + 2, PANEL_H + 2, FOCUS_COLOR);
			ItemStack[] page = pages.get(panel.page());
			ItemStack shulker = page != null && panel.slot() >= 0 && panel.slot() < page.length ? page[panel.slot()] : ItemStack.EMPTY;
			String name = shulker.isEmpty() ? "Shulker Box" : shulker.getHoverName().getString();
			String suffix = " (" + VaultNames.get(panel.page()) + ")";
			String badge = rule == null ? "" : badge(rule);
			int titleW = BOX_W - 16 - (badge.isEmpty() ? 0 : font.width(badge) + 4);
			name = font.plainSubstrByWidth(name, Math.max(20, titleW - font.width(suffix))) + suffix;
			g.text(font, font.plainSubstrByWidth(name, titleW), x + 8, top + 6, TITLE_COLOR, false);
			if (!badge.isEmpty()) g.text(font, badge, x + BOX_W - 8 - font.width(badge), top + 6, 0xFF1E7A32, false);
		}

		// Slot contents (the textures already draw the slot backgrounds)
		if (ruleSpot >= 0 && panels[ruleSpot] == null) ruleSpot = -1; // its panel closed
		Slot hovered = popupRow(mx, my) != -2 ? null : slotAt(mx, my);
		for (Slot s : slots()) {
			boolean vault = s.addr().area() == AREA_VAULT;
			if (vault) g.enableScissor(gridX, VAULT_TOP, gridX + GRID_W, VAULT_TOP + vaultH);
			ItemStack stack = stackAt(s.addr());
			if (!stack.isEmpty()) {
				g.item(stack, s.x() + 1, s.y() + 1);
				g.itemDecorations(font, stack, s.x() + 1, s.y() + 1);
			}
			if (s.nav()) g.fill(s.x() + 1, s.y() + 1, s.x() + S - 1, s.y() + S - 1, 0x90000000);
			else if (s == hovered || drag != null && drag.contains(s.addr())) {
				g.fill(s.x() + 1, s.y() + 1, s.x() + S - 1, s.y() + S - 1, 0x80FFFFFF);
			}
			if (vault) {
				for (int p = 0; p < PANELS; p++) {
					Panel panel = panels[p];
					if (panel != null && panel.page() == s.addr().index() && panel.slot() == s.addr().slot()) {
						g.outline(s.x(), s.y(), S, S, PANEL_COLORS[p]);
						g.outline(s.x() + 1, s.y() + 1, S - 2, S - 2, PANEL_COLORS[p]);
					}
				}
				g.disableScissor();
			}
		}

		if (ruleSpot >= 0) {
			g.nextStratum();
			int px = columnX(PANEL_COLUMN[ruleSpot]), py = popupY(), hoverRow = popupRow(mx, my);
			g.fill(px, py, px + BOX_W, py + POP_H, 0xF0100010);
			g.outline(px, py, BOX_W, POP_H, PANEL_COLORS[ruleSpot]);
			String[] modes = {"Off", "Refill when empty", "Replace when full"};
			for (int r = 0; r < POP_ROWS; r++) {
				int ry = py + 3 + r * POP_ROW;
				if (r == 0) {
					String header = "Auto-replace from " + VaultNames.get(panels[ruleSpot].page());
					g.text(font, font.plainSubstrByWidth(header, BOX_W - 12), px + 6, ry + 2, 0xFFFFFFFF, false);
					continue;
				}
				boolean modeRow = r <= 3;
				String label = modeRow ? modes[r - 1] : matchLabel(ruleSpot, r - 4);
				boolean selected = modeRow ? ruleMode == r - 1 : ruleMatch == r - 4;
				boolean enabled = label != null;
				if (!enabled) label = "Has item: (box is empty)";
				if (r == 4) g.fill(px + 4, ry - 1, px + BOX_W - 4, ry, 0xFF404040);
				if (r == hoverRow && enabled) g.fill(px + 2, ry, px + BOX_W - 2, ry + POP_ROW, 0x30FFFFFF);
				g.outline(px + 6, ry + 2, 7, 7, 0xFFAAAAAA);
				if (selected) g.fill(px + 8, ry + 4, px + 11, ry + 7, 0xFF55FF55);
				int color = !enabled ? 0xFF555555 : !modeRow && ruleMode == 0 ? 0xFF888888 : 0xFFFFFFFF;
				g.text(font, font.plainSubstrByWidth(label, BOX_W - 24), px + 18, ry + 2, color, false);
			}
		}

		ItemStack carried = carried();
		if (!carried.isEmpty()) {
			g.nextStratum();
			g.item(carried, (int) mx - 8, (int) my - 8);
			g.itemDecorations(font, carried, (int) mx - 8, (int) my - 8);
		}
		g.pose().popMatrix();

		if (carried.isEmpty() && hovered != null) {
			ItemStack stack = stackAt(hovered.addr());
			if (!stack.isEmpty()) g.setTooltipForNextFrame(font, stack, realX, realY);
		} else if (hoveredStation >= 0) {
			g.setTooltipForNextFrame(font, STATION_ICONS[hoveredStation].getHoverName(), realX, realY);
		} else if (carried.isEmpty() && hoveredRecipe >= 0) {
			g.setTooltipForNextFrame(font, stonecutterRecipes.get(hoveredRecipe), realX, realY);
		} else if (carried.isEmpty() && renaming == 0 && titleAt(mx, my) != 0) {
			g.setTooltipForNextFrame(font, Component.literal("Right-click to rename"), realX, realY);
		} else if (carried.isEmpty() && ruleSpot < 0 && panelTitleAt(mx, my) >= 0) {
			g.setTooltipForNextFrame(font, Component.literal("Right-click: auto-replace when empty or full"), realX, realY);
		}
	}

	// ---- input ----

	/**
	 * Protocol button (0 left, 1 right, 2 middle, -1 other). 26.3 numbers mouse buttons from 1
	 * (InputConstants.MOUSE_BUTTON_LEFT = 1, MIDDLE = 2, RIGHT = 3), not GLFW's 0/2/1.
	 */
	private static int wireButton(MouseButtonEvent event) {
		return switch (event.button()) {
			case InputConstants.MOUSE_BUTTON_LEFT -> 0;
			case InputConstants.MOUSE_BUTTON_RIGHT -> 1;
			case InputConstants.MOUSE_BUTTON_MIDDLE -> 2;
			default -> -1;
		};
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		layout();
		double x = vx(event.x()), y = vy(event.y());
		if (renaming != 0) finishRename(true);
		int button = wireButton(event);
		if (ruleSpot >= 0) {
			int row = popupRow(x, y);
			if (row == -2) ruleSpot = -1; // a click outside only closes the popup
			else if (button == 0 && (row >= 1 && row <= 3 || row >= 4 && matchLabel(ruleSpot, row - 4) != null)) {
				if (row <= 3) ruleMode = row - 1;
				else ruleMatch = row - 4;
				PanelRules.set(ruleSpot, ruleMode == 0 ? null : PanelRules.from(ruleSpot, ruleMode, ruleMatch));
			}
			return true;
		}
		int station = stationAt(x, y);
		if (station >= 0) {
			if (button == 0) openStation(station);
			return true;
		}
		int recipe = recipeAt(x, y);
		if (recipe >= 0) {
			if (button == 0) {
				stonecutterSelect(recipe);
				minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_STONECUTTER_SELECT_RECIPE, 1));
			}
			return true;
		}
		int title = titleAt(x, y);
		if (button == 1 && title != 0 && carried().isEmpty()) {
			renaming = title;
			renameText = VaultNames.get(title);
			return true;
		}
		int spot = panelTitleAt(x, y);
		if (button == 1 && spot >= 0 && carried().isEmpty()) {
			PanelRules.Rule r = PanelRules.get(spot);
			ruleSpot = spot;
			ruleMode = r == null ? 0 : r.mode();
			ruleMatch = r == null ? PanelRules.BY_NAME : r.match();
			return true;
		}
		int outlined = ruleOutlineAt(x, y);
		if (button == 1 && outlined >= 0) {
			PanelRules.set(outlined, null);
			return true;
		}
		Slot slot = slotAt(x, y);
		if (button == 0 || button == 1) {
			if (slot == null) {
				if (!insideBox(x, y) && !carried().isEmpty()) click(new Addr(AREA_OUTSIDE, 0, 0), PICKUP, button);
			} else if (isResult(slot.addr())) {
				click(slot.addr(), event.hasShiftDown() ? QUICK_MOVE : PICKUP, event.hasShiftDown() ? 0 : button);
			} else if (event.hasShiftDown()) {
				ItemStack clicked = stackAt(slot.addr());
				if (event.hasControlDown() && event.hasAltDown()) {
					moveAll(slot.addr(), s -> true);
				} else if (event.hasControlDown()) {
					if (!clicked.isEmpty()) moveAll(slot.addr(), s -> ItemStack.isSameItemSameComponents(s, clicked));
				} else if (doubleClick && button == 0 && !(lastQuickMoved.isEmpty() && carried().isEmpty())) {
					// Vanilla Shift+double-click: move every stack like the first click's item (or the held one).
					ItemStack match = lastQuickMoved.isEmpty() ? carried().copy() : lastQuickMoved;
					moveAll(slot.addr(), s -> ItemStack.isSameItemSameComponents(s, match));
					lastQuickMoved = ItemStack.EMPTY;
				} else {
					lastQuickMoved = clicked.copy(); // first click empties the slot; remember it for a double-click
					click(slot.addr(), QUICK_MOVE, 0);
					if (button == 0) {
						shiftDrag = new LinkedHashSet<>();
						shiftDrag.add(slot.addr());
					}
				}
			} else if (!carried().isEmpty()) {
				// Wait for release: one slot = PICKUP, several = DRAG.
				drag = new LinkedHashSet<>();
				drag.add(slot.addr());
				dragButton = button;
			} else {
				click(slot.addr(), PICKUP, button);
			}
			return true;
		}
		if (button == 2 && slot != null && slot.addr().area() == AREA_VAULT
				&& Block.byItem(stackAt(slot.addr()).getItem()) instanceof ShulkerBoxBlock) {
			click(slot.addr(), OPEN_SHULKER, 0);
			return true;
		}
		return slotKey(slot, k -> k.matchesMouse(event), event.hasControlDown(), event.hasShiftDown()) || super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		layout();
		if (shiftDrag != null && wireButton(event) == 0) {
			Slot slot = slotAt(vx(event.x()), vy(event.y()));
			if (slot != null && !isResult(slot.addr()) && shiftDrag.add(slot.addr()) && !stackAt(slot.addr()).isEmpty()) click(slot.addr(), QUICK_MOVE, 0);
			return true;
		}
		if (drag != null && wireButton(event) == dragButton) {
			Slot slot = slotAt(vx(event.x()), vy(event.y()));
			if (slot != null && !isResult(slot.addr())) drag.add(slot.addr());
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (shiftDrag != null && wireButton(event) == 0) {
			shiftDrag = null;
			return true;
		}
		if (drag != null && wireButton(event) == dragButton) {
			List<Addr> covered = new ArrayList<>(drag);
			drag = null;
			if (covered.size() == 1) click(covered.getFirst(), PICKUP, dragButton);
			else drag(dragButton, covered);
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		layout();
		double x = vx(mouseX), y = vy(mouseY);
		Side cutter = side(2);
		// Stonecutter recipe list and its scrollbar
		if (cutter != null && maxCutterRow() > 0 && x >= cutter.x() + 52 && x < cutter.x() + 131 && y >= cutter.y() + 14 && y < cutter.y() + 70) {
			cutterRow = Math.clamp(cutterRow - (int) Math.signum(scrollY), 0, maxCutterRow());
			return true;
		}
		if (minecraft.hasAltDown()) {
			// Item Scroller style: down pushes to the other side, up pulls matching items in.
			Slot slot = slotAt(x, y);
			ItemStack stack = slot != null ? stackAt(slot.addr()) : ItemStack.EMPTY;
			if (!stack.isEmpty() && carried().isEmpty() && !isResult(slot.addr())) {
				Addr a = slot.addr();
				if (scrollY < 0) {
					if (minecraft.hasControlDown()) moveAll(a, s -> ItemStack.isSameItemSameComponents(s, stack));
					else click(a, minecraft.hasShiftDown() ? QUICK_MOVE : MOVE_ONE, 0);
				} else if (scrollY > 0) {
					click(a, PULL, minecraft.hasShiftDown() ? 1 : 0);
				}
			}
			return true;
		}
		scroll =Math.clamp(scroll - scrollY * (pageH() + GAP), 0, maxScroll());
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (renaming != 0) {
			if (event.isEscape()) finishRename(false);
			else if (event.isConfirmation()) finishRename(true);
			else if (event.key() == InputConstants.KEY_BACKSPACE && !renameText.isEmpty()) {
				renameText = renameText.substring(0, renameText.offsetByCodePoints(renameText.length(), -1));
			}
			return true; // swallow everything else (hotbar keys, inventory key) while typing
		}
		if (ruleSpot >= 0 && event.isEscape()) {
			ruleSpot = -1;
			return true;
		}
		if (super.keyPressed(event)) return true; // Esc
		if (minecraft.options.keyInventory.matches(event)) {
			onClose();
			return true;
		}
		layout();
		return slotKey(slotAt(vx(mouseX), vy(mouseY)), k -> k.matches(event), event.hasControlDown(), event.hasShiftDown());
	}

	@Override
	public boolean charTyped(CharacterEvent event) {
		if (renaming == 0) return super.charTyped(event);
		if (event.isAllowedChatCharacter() && renameText.codePointCount(0, renameText.length()) < VaultNames.MAX_LENGTH) {
			renameText += event.codepointAsString();
		}
		return true;
	}

	private void finishRename(boolean save) {
		if (save) VaultNames.set(renaming, renameText);
		renaming = 0;
	}

	/** Shift-clicks every non-empty slot in {@code a}'s box (vault page, panel, inventory, station) that matches. */
	private void moveAll(Addr a, Predicate<ItemStack> matches) {
		List<Addr> box = new ArrayList<>();
		int size = rows() * 9;
		switch (a.area()) {
			case AREA_VAULT -> { for (int s = 0; s < size; s++) if (s != size - 9 && s != size - 1) box.add(new Addr(AREA_VAULT, a.index(), s)); }
			case AREA_PANEL -> { for (int s = 0; s < PANEL_SLOTS; s++) box.add(new Addr(AREA_PANEL, a.index(), s)); }
			case AREA_PLAYER -> { for (int s = 0; s < 36; s++) box.add(new Addr(AREA_PLAYER, 0, s)); }
			case AREA_CRAFT -> { for (int s = 0; s < 9; s++) box.add(new Addr(AREA_CRAFT, 0, s)); }
			case AREA_STONECUTTER -> box.add(new Addr(AREA_STONECUTTER, 0, 0));
			case AREA_ENDER -> { for (int s = 0; s < ender.length; s++) box.add(new Addr(AREA_ENDER, 0, s)); }
			default -> { }
		}
		for (Addr b : box) {
			ItemStack s = stackAt(b);
			if (!s.isEmpty() && matches.test(s)) click(b, QUICK_MOVE, 0);
		}
	}

	/** Number keys, swap-offhand and drop over a slot, using the player's keybinds. */
	private boolean slotKey(Slot slot, Predicate<KeyMapping> pressed, boolean ctrl, boolean shift) {
		if (slot == null) return false;
		boolean result = isResult(slot.addr()); // a result slot can't take items, so no SWAP
		KeyMapping[] hotbar = minecraft.options.keyHotbarSlots;
		for (int i = 0; i < 9; i++) {
			if (pressed.test(hotbar[i])) {
				if (!result) click(slot.addr(), SWAP, i);
				return true;
			}
		}
		if (pressed.test(minecraft.options.keySwapOffhand)) {
			if (!result) click(slot.addr(), SWAP, 40);
			return true;
		}
		if (pressed.test(minecraft.options.keyDrop)) {
			// Ctrl+Shift+Q on a result = button 2: craft everything and drop it.
			if (carried().isEmpty()) click(slot.addr(), THROW, ctrl && shift && result ? 2 : ctrl ? 1 : 0);
			return true;
		}
		return false;
	}

	@Override
	public void removed() {
		if (renaming != 0) finishRename(true);
		editorClosed();
		super.removed();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
