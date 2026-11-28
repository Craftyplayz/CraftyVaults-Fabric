package dev.craftyplayz.craftyvaults;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

public class VaultOverviewScreen extends Screen {
	private static final Identifier SLOT = Identifier.withDefaultNamespace("container/slot");
	private static final int SLOT_SIZE = 18, PAD = 4, TITLE_H = 12, GAP = 8, TOP = 24, BOTTOM = 8;
	private static final int PAGE_W = 9 * SLOT_SIZE + 2 * PAD;

	private double scroll;

	public VaultOverviewScreen() {
		super(Component.literal("CraftyVaults"));
	}

	/** 3 per row, fewer only if the window is too narrow. */
	private int columns() {
		return Math.max(1, Math.min(3, (width - 16 + GAP) / (PAGE_W + GAP)));
	}

	private int pageHeight() {
		return TITLE_H + CraftyVaultsClient.rows * SLOT_SIZE + 2 * PAD;
	}

	private int pageX(int index) {
		int cols = columns();
		int left = (width - (cols * PAGE_W + (cols - 1) * GAP)) / 2;
		return left + (index % cols) * (PAGE_W + GAP);
	}

	private int pageY(int index) {
		return TOP - (int) scroll + (index / columns()) * (pageHeight() + GAP);
	}

	private int maxScroll() {
		int pageRows = (CraftyVaultsClient.pageCount + columns() - 1) / columns();
		int content = pageRows * (pageHeight() + GAP) - GAP;
		return Math.max(0, content - (height - TOP - BOTTOM));
	}

	private boolean inContent(double y) {
		return y >= TOP && y < height - BOTTOM;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(g, mouseX, mouseY, partialTick);
		g.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);

		if (!CraftyVaultsClient.infoReceived || CraftyVaultsClient.pageCount == 0) {
			String msg = CraftyVaultsClient.infoReceived ? "No vault pages" : "Loading…";
			g.centeredText(font, msg, width / 2, height / 2, 0xFFAAAAAA);
			return;
		}
		scroll = Math.clamp(scroll, 0, maxScroll());

		ItemStack hovered = ItemStack.EMPTY;
		g.enableScissor(0, TOP, width, height - BOTTOM);
		for (int i = 0; i < CraftyVaultsClient.pageCount; i++) {
			int x = pageX(i), y = pageY(i), h = pageHeight();
			if (y + h < TOP || y > height - BOTTOM) continue;
			int page = i + 1;
			g.fill(x, y, x + PAGE_W, y + h, 0xC0101010);
			g.text(font, "Vault " + page, x + PAD, y + PAD, 0xFFFFFFFF);

			ItemStack[] slots = CraftyVaultsClient.pages.get(page);
			int gridY = y + PAD + TITLE_H;
			if (slots == null) {
				g.centeredText(font, "Loading…", x + PAGE_W / 2, gridY + CraftyVaultsClient.rows * SLOT_SIZE / 2 - 4, 0xFFAAAAAA);
				continue;
			}
			for (int s = 0; s < CraftyVaultsClient.rows * 9; s++) {
				int sx = x + PAD + (s % 9) * SLOT_SIZE, sy = gridY + (s / 9) * SLOT_SIZE;
				g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT, sx, sy, SLOT_SIZE, SLOT_SIZE);
				ItemStack stack = s < slots.length ? slots[s] : ItemStack.EMPTY;
				if (!stack.isEmpty()) {
					g.item(stack, sx + 1, sy + 1);
					g.itemDecorations(font, stack, sx + 1, sy + 1);
				}
				if (inContent(mouseY) && mouseX >= sx && mouseX < sx + SLOT_SIZE && mouseY >= sy && mouseY < sy + SLOT_SIZE) {
					g.fill(sx + 1, sy + 1, sx + SLOT_SIZE - 1, sy + SLOT_SIZE - 1, 0x80FFFFFF);
					hovered = stack;
				}
			}
		}
		g.disableScissor();
		if (!hovered.isEmpty()) g.setTooltipForNextFrame(font, hovered, mouseX, mouseY);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (event.button() == 0 && inContent(event.y()) && CraftyVaultsClient.infoReceived) {
			for (int i = 0; i < CraftyVaultsClient.pageCount; i++) {
				int x = pageX(i), y = pageY(i);
				if (event.x() >= x && event.x() < x + PAGE_W && event.y() >= y && event.y() < y + pageHeight()) {
					CraftyVaultsClient.openPage(i + 1);
					return true;
				}
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		scroll = Math.clamp(scroll - scrollY * 20, 0, maxScroll());
		return true;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
