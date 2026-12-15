package com.retrotechie.MusicJam.Screens;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.MusicJam.Station.StationDirectory;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The stations anyone can tune in to: what is on, how many are listening, and a way in.
 *
 * <p>Only the stations whose hosts chose to be listed appear here. A station is private unless
 * somebody asks otherwise, because being listed means publishing the join code - see
 * {@link StationDirectory} for why that cannot be avoided and what it costs.
 *
 * <p>The filter box is applied to the copy already fetched rather than by asking the relay again.
 * A directory is a handful of rows, so filtering locally is instant and costs the relay nothing.
 */
public class StationBrowseScreen extends Screen {

	private static final int CONTENT_MAX = 400;
	private static final int ROW_HEIGHT = 20;
	private static final int ITEM_HEIGHT = 24;
	private static final int GAP = 4;

	private static final int REFRESH_WIDTH = 68;

	private static final int TEXT = 0xFFFFFFFF;
	private static final int DIM = 0xFF9A9AA6;
	private static final int LIVE = 0xFF57E0B4;

	private EditBox filterBox;
	private StationList list;
	private Button joinButton;

	//Everything the relay last said, before the filter box narrows it down. Named in full because
	//ObjectSelectionList has an Entry of its own.
	private List<StationDirectory.Entry> all = new ArrayList<>();

	private boolean fetched = false;
	private boolean loading = false;
	private String status = "";

	public StationBrowseScreen() {
		super(Component.literal("Public Stations"));
	}

	/** Opens the browser on the next client tick. See ScreenOpener for why it cannot be direct. */
	public static void request() {
		ScreenOpener.request(StationBrowseScreen::new);
	}

	//Browsing for a station is no reason to stop the music that is already playing.
	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		int content = Math.min(this.width - 40, CONTENT_MAX);
		int left = (this.width - content) / 2;
		int filterWidth = content - REFRESH_WIDTH - GAP;

		filterBox = new EditBox(this.font, left, 30, filterWidth, ROW_HEIGHT, Component.literal("Filter"));
		filterBox.setMaxLength(60);
		filterBox.setHint(Component.literal("filter by host or song"));
		filterBox.setResponder(text -> applyFilter());
		addRenderableWidget(filterBox);

		addRenderableWidget(Button.builder(Component.literal("Refresh"), button -> refresh())
				.bounds(left + filterWidth + GAP, 30, REFRESH_WIDTH, ROW_HEIGHT)
				.build());

		int listTop = 56;
		int listBottom = this.height - 56;

		list = new StationList(this.minecraft, this.width, Math.max(ITEM_HEIGHT, listBottom - listTop), listTop, content);
		addRenderableWidget(list);

		int half = (content - GAP) / 2;

		joinButton = addRenderableWidget(Button.builder(Component.literal("Tune in"), button -> joinSelected())
				.bounds(left, this.height - 52, half, ROW_HEIGHT)
				.build());

		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
				.bounds(left + half + GAP, this.height - 52, content - half - GAP, ROW_HEIGHT)
				.build());

		//Survives a resize: the widgets are rebuilt, but what the relay already said is still good.
		applyFilter();
		refreshControls();
	}

	@Override
	public void tick() {
		//The first fetch happens here rather than in init(), so it cannot race the screen becoming
		//the current one, and so a resize rebuilding the widgets does not fetch all over again.
		if(!fetched) {
			fetched = true;
			refresh();
		}

		refreshControls();
	}

	private void refresh() {
		loading = true;
		status = "Asking the relay...";

		StationDirectory.fetch((stations, error) -> {
			loading = false;

			//Not checked against the current screen, for the same reason as in SearchScreen: a
			//screen nobody is looking at is harmless to fill in, and a wrong check silently throws
			//away an answer that did arrive.
			if(this.minecraft == null) {
				return;
			}

			if(error != null) {
				status = error;
				return;
			}

			all = stations;
			status = stations.isEmpty()
					? "No public stations right now. Open one with /jamcraft station host public."
					: stations.size() + " station" + (stations.size() == 1 ? "" : "s") + " on air";

			applyFilter();
			refreshControls();
		});
	}

	private void applyFilter() {
		String needle = filterBox == null ? "" : filterBox.getValue().trim().toLowerCase(Locale.ROOT);
		List<StationDirectory.Entry> shown = new ArrayList<>();

		for(StationDirectory.Entry entry : all) {
			if(needle.isEmpty()
					|| entry.name.toLowerCase(Locale.ROOT).contains(needle)
					|| entry.playing.toLowerCase(Locale.ROOT).contains(needle)) {
				shown.add(entry);
			}
		}

		if(list != null) {
			list.show(shown);
		}

		refreshControls();
	}

	private void joinSelected() {
		StationEntry selected = list.getSelected();

		//Only closes when something actually happened: tuning in is refused while already in a
		//station, and a screen that shut anyway would look as though it had worked.
		if(selected != null && StationClient.joinRelay(selected.station.code)) {
			onClose();
		}
	}

	private void refreshControls() {
		joinButton.active = list != null && list.getSelected() != null && !loading;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);

		graphics.centeredText(font, getTitle(), this.width / 2, 12, TEXT);

		if(!status.isBlank()) {
			graphics.centeredText(font, Component.literal(status), this.width / 2, this.height - 66, DIM);
		}
	}

	//--- the list ------------------------------------------------------------------------------

	private class StationList extends ObjectSelectionList<StationEntry> {

		private final int rowWidth;

		StationList(Minecraft minecraft, int width, int height, int y, int rowWidth) {
			super(minecraft, width, height, y, ITEM_HEIGHT);
			this.rowWidth = rowWidth;
		}

		@Override
		public int getRowWidth() {
			return rowWidth;
		}

		void show(List<StationDirectory.Entry> stations) {
			//Selection is by row, so it cannot survive the rows being replaced.
			StationEntry was = getSelected();
			String wasCode = was == null ? "" : was.station.code;

			clearEntries();

			for(StationDirectory.Entry station : stations) {
				StationEntry row = new StationEntry(station);
				addEntry(row);

				//Keeps the same station picked across a refresh, which happens under the player.
				if(station.code.equals(wasCode)) {
					setSelected(row);
				}
			}
		}
	}

	private class StationEntry extends ObjectSelectionList.Entry<StationEntry> {

		private final StationDirectory.Entry station;

		StationEntry(StationDirectory.Entry station) {
			this.station = station;
		}

		@Override
		public Component getNarration() {
			return Component.literal(station.title() + ", " + listeners() + ", playing " + playing());
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
			Font font = StationBrowseScreen.this.font;

			int x = getContentX();
			int y = getContentY() + 2;
			int width = getContentWidth();

			//The listener count is pinned right on the first line, the name gets what is left.
			String count = listeners();
			int countRoom = font.width(count) + 6;

			graphics.text(font, Component.literal(fit(font, station.title(), width - countRoom)), x, y, TEXT);
			graphics.text(font, Component.literal(count), x + width - font.width(count), y, DIM);

			graphics.text(font, Component.literal(fit(font, playing(), width)), x, y + font.lineHeight + 1,
					station.playing.isBlank() ? DIM : LIVE);
		}

		private String listeners() {
			return station.listeners + " listening";
		}

		private String playing() {
			return station.playing.isBlank() ? "nothing on air" : "♪ " + station.playing;
		}

		@Override
		public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubled) {
			list.setSelected(this);
			refreshControls();

			//A double click is the obvious "just tune in" gesture.
			if(doubled) {
				joinSelected();
			}

			return true;
		}
	}

	//Song titles and player names are arbitrary length, and the row has a hard edge.
	private static String fit(Font font, String text, int maxWidth) {
		if(maxWidth <= 0 || font.width(text) <= maxWidth) {
			return text;
		}

		return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("..."))) + "...";
	}
}
