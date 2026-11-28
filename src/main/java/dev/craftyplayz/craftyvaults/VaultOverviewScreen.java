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
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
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
	private static final int S = 18, BOX_W = 176, GAP = 2, MARGIN = 4, HEADER = 12;
	/** Top-left of the first slot background inside a chest/shulker texture. */
	private static final int SLOT_X = 7, SLOT_Y = 17;
	private static final int COLS = 5, VISIBLE_ROWS = 3, SCROLLBAR_W = 4;
	private static final int GRID_W = COLS * BOX_W + (COLS - 1) * GAP; // 888
	private static final int W = MARGIN + GRID_W + 3 + SCROLLBAR_W + MARGIN; // 903
	/** Panel box: shulker texture rows 0-71 plus its 7px bottom border. */
	private static final int PANEL_H = 71 + 7;
	/** Inventory box: shulker texture top border (4px) plus its inventory section (y 71-166). */
	private static final int INV_H = 4 + 95, INV_LABEL_Y = 5, INV_SLOT_Y = 16, HOTBAR_Y = 74;
	private static final int VAULT_TOP = MARGIN + HEADER;
	/** Bottom-row column of each panel: 1 and 0 left of the inventory (column 2), 2 and 3 right. */
	private static final int[] PANEL_COLUMN = {1, 0, 3, 4};
	private static final int INV_COLUMN = 2;
	private static final int[] PANEL_COLORS = {0xFFFFAA00, 0xFF55FFFF, 0xFFFF55FF, 0xFF55FF55};
	private static final int TITLE_COLOR = 0xFF404040, FOCUS_COLOR = 0xB0FFFFFF;

	/** A drawn slot (background top-left, virtual coordinates); nav slots are drawn but never clickable. */
	private record Slot(Addr addr, int x, int y, boolean nav) {}

	private double scroll;
	private int mouseX, mouseY; // last real mouse position, for key presses over a slot
	private LinkedHashSet<Addr> drag; // slots covered by the current cursor-item drag
	private int dragButton;
	private int renaming; // page whose title is being edited, 0 = none
	private String renameText = "";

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

	private static int virtualH() {
		return bottomTop() + INV_H + MARGIN;
	}

	private static int columnX(int column) {
		return MARGIN + column * (BOX_W + GAP);
	}

	private static int maxScroll() {
		int pageRows = (pageCount + COLS - 1) / COLS;
		return Math.max(0, pageRows * (pageH() + GAP) - GAP - vaultH());
	}

	/** GUI units per virtual pixel: a whole number of screen pixels when the window is big enough. */
	private float scale() {
		Window win = minecraft.getWindow();
		int k = Math.min(win.getWidth() / W, win.getHeight() / virtualH());
		return k >= 1 ? (float) k / win.getGuiScale() : Math.min(width / (float) W, height / (float) virtualH());
	}

	/** Centred, snapped to a whole screen pixel so the integer scale stays sharp. */
	private float originX() {
		Window win = minecraft.getWindow();
		return Math.round((win.getWidth() - W * scale() * win.getGuiScale()) / 2) / (float) win.getGuiScale();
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

	private static int pageX(int i) {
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
		return out;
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

	/** Inside a drawn box (vault area, inventory, open panel): a click there is not OUTSIDE. */
	private static boolean insideBox(double x, double y) {
		if (x >= MARGIN && x < MARGIN + GRID_W && inVaultView(y)) return true;
		int top = bottomTop();
		if (inBox(x, y, columnX(INV_COLUMN), top, INV_H)) return true;
		for (int p = 0; p < PANELS; p++) {
			if (panels[p] != null && inBox(x, y, columnX(PANEL_COLUMN[p]), top, PANEL_H)) return true;
		}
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
			default -> null;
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

	private String title(int page) {
		if (page == renaming) return renameText + ((System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
		return VaultNames.get(page);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int realX, int realY, float partialTick) {
		super.extractRenderState(g, realX, realY, partialTick);
		mouseX = realX;
		mouseY = realY;
		scroll = Math.clamp(scroll, 0, maxScroll());
		double mx = vx(realX), my = vy(realY);
		float scale = scale();

		g.pose().pushMatrix();
		g.pose().translate(originX(), originY());
		g.pose().scale(scale, scale);

		g.centeredText(font, title, W / 2, MARGIN + 1, 0xFFFFFFFF);
		int vaultH = vaultH(), top = bottomTop(), pageH = pageH(), rows = rows();

		// Vault pages (chest texture: header + rows, then its bottom border)
		g.enableScissor(MARGIN - 1, VAULT_TOP - 1, MARGIN + GRID_W + 1, VAULT_TOP + vaultH + 1);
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
			g.centeredText(font, msg, MARGIN + GRID_W / 2, VAULT_TOP + vaultH / 2 - 4, 0xFFFFFFFF);
		}
		g.disableScissor();
		int maxScroll = maxScroll();
		if (maxScroll > 0) {
			int sx = MARGIN + GRID_W + 3, content = vaultH + maxScroll;
			int thumbH = Math.max(16, vaultH * vaultH / content);
			int thumbY = VAULT_TOP + (int) ((vaultH - thumbH) * scroll / maxScroll);
			g.fill(sx, VAULT_TOP, sx + SCROLLBAR_W, VAULT_TOP + vaultH, 0x80000000);
			g.fill(sx, thumbY, sx + SCROLLBAR_W, thumbY + thumbH, 0xFFC6C6C6);
		}

		// Bottom row: inventory and open shulker panels (shulker texture)
		int invX = columnX(INV_COLUMN);
		blit(g, SHULKER, invX, top, 0, BOX_W, 4);
		blit(g, SHULKER, invX, top + 4, 71, BOX_W, 95);
		g.text(font, "Inventory", invX + 8, top + INV_LABEL_Y, TITLE_COLOR, false);
		for (int p = 0; p < PANELS; p++) {
			Panel panel = panels[p];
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
			name = font.plainSubstrByWidth(name, Math.max(20, BOX_W - 16 - font.width(suffix))) + suffix;
			g.text(font, font.plainSubstrByWidth(name, BOX_W - 16), x + 8, top + 6, TITLE_COLOR, false);
		}

		// Slot contents (the textures already draw the slot backgrounds)
		Slot hovered = slotAt(mx, my);
		for (Slot s : slots()) {
			boolean vault = s.addr().area() == AREA_VAULT;
			if (vault) g.enableScissor(MARGIN, VAULT_TOP, MARGIN + GRID_W, VAULT_TOP + vaultH);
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
		} else if (carried.isEmpty() && renaming == 0 && titleAt(mx, my) != 0) {
			g.setTooltipForNextFrame(font, Component.literal("Right-click to rename"), realX, realY);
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
		double x = vx(event.x()), y = vy(event.y());
		if (renaming != 0) finishRename(true);
		int button = wireButton(event);
		int title = titleAt(x, y);
		if (button == 1 && title != 0 && carried().isEmpty()) {
			renaming = title;
			renameText = VaultNames.get(title);
			return true;
		}
		Slot slot = slotAt(x, y);
		if (button == 0 || button == 1) {
			if (slot == null) {
				if (!insideBox(x, y) && !carried().isEmpty()) click(new Addr(AREA_OUTSIDE, 0, 0), PICKUP, button);
			} else if (event.hasShiftDown()) {
				click(slot.addr(), QUICK_MOVE, 0);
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
		return slotKey(slot, k -> k.matchesMouse(event), event.hasControlDown()) || super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (drag != null && wireButton(event) == dragButton) {
			Slot slot = slotAt(vx(event.x()), vy(event.y()));
			if (slot != null) drag.add(slot.addr());
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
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
		scroll = Math.clamp(scroll - scrollY * (pageH() + GAP), 0, maxScroll());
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
		if (super.keyPressed(event)) return true; // Esc
		if (minecraft.options.keyInventory.matches(event)) {
			onClose();
			return true;
		}
		return slotKey(slotAt(vx(mouseX), vy(mouseY)), k -> k.matches(event), event.hasControlDown());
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

	/** Number keys, swap-offhand and drop over a slot, using the player's keybinds. */
	private boolean slotKey(Slot slot, Predicate<KeyMapping> pressed, boolean ctrl) {
		if (slot == null) return false;
		KeyMapping[] hotbar = minecraft.options.keyHotbarSlots;
		for (int i = 0; i < 9; i++) {
			if (pressed.test(hotbar[i])) {
				click(slot.addr(), SWAP, i);
				return true;
			}
		}
		if (pressed.test(minecraft.options.keySwapOffhand)) {
			click(slot.addr(), SWAP, 40);
			return true;
		}
		if (pressed.test(minecraft.options.keyDrop)) {
			if (carried().isEmpty()) click(slot.addr(), THROW, ctrl ? 1 : 0);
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
