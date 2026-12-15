package com.retrotechie.MusicJam.Screens;

import java.util.List;

import com.retrotechie.MusicJam.Commands.Search;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.resources.Favorites;
import com.retrotechie.resources.SongManager;
import com.retrotechie.resources.SongRuntime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Finding something to play: a search box, a scrolling list of results, and the songs kept in
 * {@link Favorites}.
 *
 * <p>This is what closes the one hole in GUI mode. Everything else the mod does has a screen, but
 * search results had nowhere to go except chat, so they were printed even with chat silenced.
 *
 * <p>The list is single select with the actions underneath it, the same shape as vanilla's world
 * and server pickers, rather than buttons inside every row. A row is then just text, which keeps
 * it readable at any width and avoids hit testing inside a scrolling viewport.
 */
public class SearchScreen extends Screen {

	private static final int SAMPLE_SECONDS = 15;

	private static final int CONTENT_MAX = 400;
	private static final int ROW_HEIGHT = 20;
	private static final int ITEM_HEIGHT = 14;
	private static final int GAP = 4;

	private static final int COUNT_WIDTH = 40;
	private static final int SEARCH_WIDTH = 62;

	private static final int TEXT = 0xFFFFFFFF;
	private static final int DIM = 0xFF9A9AA6;
	private static final int SAVED = 0xFFF0C040;

	//What the command asked for, so "/jamcraft search cats" opens the screen already searching.
	private final String openWith;
	private boolean searchedOnOpen = false;

	private EditBox queryBox;
	private EditBox countBox;
	private ResultList list;

	private Button playButton;
	private Button sampleButton;
	private Button saveButton;

	private boolean showingFavorites = false;
	private boolean searching = false;
	private String status = "";

	public SearchScreen() {
		this("");
	}

	public SearchScreen(String query) {
		super(Component.literal("JamCraft Search"));
		this.openWith = query == null ? "" : query.trim();
	}

	/** Opens the screen on the next client tick, optionally searching for something at once. */
	public static void request(String query) {
		//The query rides on the screen rather than in a static field. A static was consumed by
		//whichever init() ran first, and init() runs again on every resize, so the one thing that
		//had to survive until the screen was really up was the one thing that did not.
		ScreenOpener.request(() -> new SearchScreen(query));
	}

	//Music is the point, so pausing the game while picking a song would be unhelpful.
	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		int content = Math.min(this.width - 40, CONTENT_MAX);
		int left = (this.width - content) / 2;

		int queryWidth = content - COUNT_WIDTH - SEARCH_WIDTH - GAP * 2;

		//init() runs again on every resize, which builds new boxes: what was typed into the old
		//ones is carried over rather than thrown away mid-search.
		String typed = queryBox == null ? openWith : queryBox.getValue();
		String count = countBox == null ? String.valueOf(Search.DEFAULT_RESULTS) : countBox.getValue();

		queryBox = new EditBox(this.font, left, 30, queryWidth, ROW_HEIGHT, Component.literal("Search"));
		queryBox.setMaxLength(120);
		queryBox.setHint(Component.literal("what to search for"));
		queryBox.setValue(typed);
		addRenderableWidget(queryBox);

		countBox = new EditBox(this.font, left + queryWidth + GAP, 30, COUNT_WIDTH, ROW_HEIGHT, Component.literal("Results"));
		countBox.setMaxLength(2);
		countBox.setValue(count);
		addRenderableWidget(countBox);

		addRenderableWidget(Button.builder(Component.literal("Search"), button -> runSearch())
				.bounds(left + queryWidth + COUNT_WIDTH + GAP * 2, 30, SEARCH_WIDTH, ROW_HEIGHT)
				.build());

		//Tabs. Two buttons rather than a cycle, so the current one is visible at a glance.
		int half = (content - GAP) / 2;

		addRenderableWidget(Button.builder(Component.literal("Results"), button -> showTab(false))
				.bounds(left, 54, half, ROW_HEIGHT)
				.build());

		addRenderableWidget(Button.builder(Component.literal("Favorites"), button -> showTab(true))
				.bounds(left + half + GAP, 54, content - half - GAP, ROW_HEIGHT)
				.build());

		int listTop = 80;
		int listBottom = this.height - 56;

		list = new ResultList(this.minecraft, this.width, Math.max(ITEM_HEIGHT, listBottom - listTop), listTop, content);
		addRenderableWidget(list);

		int third = (content - GAP * 2) / 3;

		playButton = addRenderableWidget(Button.builder(Component.literal("Play"), button -> playSelected())
				.bounds(left, this.height - 52, third, ROW_HEIGHT)
				.build());

		sampleButton = addRenderableWidget(Button.builder(Component.literal("Sample " + SAMPLE_SECONDS + "s"), button -> sampleSelected())
				.bounds(left + third + GAP, this.height - 52, third, ROW_HEIGHT)
				.build());

		saveButton = addRenderableWidget(Button.builder(Component.literal("Save"), button -> saveSelected())
				.bounds(left + (third + GAP) * 2, this.height - 52, content - (third + GAP) * 2, ROW_HEIGHT)
				.build());

		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
				.bounds((this.width - 100) / 2, this.height - 26, 100, ROW_HEIGHT)
				.build());

		showTab(showingFavorites);
		setInitialFocus(queryBox);
		refreshControls();
	}

	@Override
	public void tick() {
		//The search the command asked for starts here rather than in init(): by the first tick the
		//screen is up and current, while init() runs while it is still being installed - and runs
		//again on every resize, which must not search a second time.
		if(!searchedOnOpen) {
			searchedOnOpen = true;

			if(!openWith.isBlank()) {
				runSearch();
			}
		}

		refreshControls();
	}

	//Enter in either box searches, which is what anyone will try before reaching for the button.
	@Override
	public boolean keyPressed(KeyEvent event) {
		boolean enter = event.key() == 257 || event.key() == 335;

		if(enter && (queryBox.isFocused() || countBox.isFocused())) {
			runSearch();
			return true;
		}

		return super.keyPressed(event);
	}

	private void runSearch() {
		String query = queryBox.getValue().trim();

		if(query.isBlank()) {
			status = "Type something to search for.";
			return;
		}

		searching = true;
		status = "Searching...";
		showingFavorites = false;

		Search.search(query, requestedCount(), results -> {
			searching = false;

			//Deliberately not checked against the current screen. A screen this player has already
			//left is an object nobody is looking at, so filling it in costs nothing - while getting
			//that check wrong loses the results of a search that really did run, which looks
			//exactly like a search that never started.
			if(this.minecraft == null) {
				return;
			}

			status = results.isEmpty()
					? "No results for " + query
					: results.size() + " result" + (results.size() == 1 ? "" : "s");

			list.show(results);
			refreshControls();
		});
	}

	//A hand typed number, so anything unusable falls back to the default rather than complaining.
	private int requestedCount() {
		try {
			return Math.max(1, Math.min(Search.MAX_RESULTS, Integer.parseInt(countBox.getValue().trim())));
		} catch (NumberFormatException e) {
			countBox.setValue(String.valueOf(Search.DEFAULT_RESULTS));
			return Search.DEFAULT_RESULTS;
		}
	}

	private void showTab(boolean favorites) {
		showingFavorites = favorites;

		if(favorites) {
			List<Song> saved = Favorites.all();
			list.show(saved);
			status = saved.isEmpty() ? "Nothing saved yet. Pick a result and press Save." : saved.size() + " saved";
		}

		refreshControls();
	}

	private Song selected() {
		ResultEntry entry = list.getSelected();
		return entry == null ? null : entry.song;
	}

	private void playSelected() {
		Song song = selected();

		//Routes to the radio station when in one, exactly as the play command does. The screen
		//only closes when something actually started: closing on a refused action reads as though
		//it worked, and the explanation in chat goes unnoticed behind the screen that just shut.
		if(song != null && SongRuntime.streamSong(song)) {
			onClose();
		}
	}

	private void sampleSelected() {
		Song song = selected();

		if(song != null) {
			SongManager.playSample(song, SAMPLE_SECONDS);
		}
	}

	private void saveSelected() {
		Song song = selected();

		if(song == null) {
			return;
		}

		boolean nowSaved = Favorites.toggle(song);
		status = nowSaved ? "Saved " + song.getSongTitle() : "Removed " + song.getSongTitle();

		//The favourites tab is a view of that file, so it has to follow the change.
		if(showingFavorites) {
			list.show(Favorites.all());
		}

		refreshControls();
	}

	private void refreshControls() {
		Song song = selected();
		boolean has = song != null;

		playButton.active = has && !searching;
		sampleButton.active = has && !searching;
		saveButton.active = has;
		saveButton.setMessage(Component.literal(has && Favorites.contains(song.getSongUrl()) ? "Unsave" : "Save"));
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

	private class ResultList extends ObjectSelectionList<ResultEntry> {

		private final int rowWidth;

		ResultList(Minecraft minecraft, int width, int height, int y, int rowWidth) {
			super(minecraft, width, height, y, ITEM_HEIGHT);
			this.rowWidth = rowWidth;
		}

		@Override
		public int getRowWidth() {
			return rowWidth;
		}

		void show(List<Song> songs) {
			clearEntries();

			for(Song song : songs) {
				addEntry(new ResultEntry(song));
			}

			setSelected(null);
			setScrollAmount(0.0);
		}
	}

	private class ResultEntry extends ObjectSelectionList.Entry<ResultEntry> {

		private final Song song;

		ResultEntry(Song song) {
			this.song = song;
		}

		@Override
		public Component getNarration() {
			return Component.literal(song.getSongTitle());
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
			Font font = SearchScreen.this.font;

			int x = getContentX();
			int y = getContentY() + (getContentHeight() - font.lineHeight) / 2;
			int width = getContentWidth();

			//The length is pinned right, and the title gets whatever is left over.
			String clock = Search.clock(song.getDuration());
			int clockRoom = clock.isEmpty() ? 0 : font.width(clock) + 6;

			boolean saved = Favorites.contains(song.getSongUrl());
			String title = (saved ? "* " : "") + song.getSongTitle();

			graphics.text(font, Component.literal(fit(font, title, width - clockRoom)), x, y, saved ? SAVED : TEXT);

			if(!clock.isEmpty()) {
				graphics.text(font, Component.literal(clock), x + width - font.width(clock), y, DIM);
			}
		}

		//Clicking a row selects it; the buttons underneath act on the selection.
		@Override
		public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubled) {
			list.setSelected(this);
			refreshControls();

			//A double click is the obvious "just play it" gesture.
			if(doubled) {
				playSelected();
			}

			return true;
		}
	}

	//Titles are arbitrary length and the row has a hard edge.
	private static String fit(Font font, String text, int maxWidth) {
		if(maxWidth <= 0 || font.width(text) <= maxWidth) {
			return text;
		}

		return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("..."))) + "...";
	}
}
