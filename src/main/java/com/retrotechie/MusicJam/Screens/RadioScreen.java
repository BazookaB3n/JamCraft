package com.retrotechie.MusicJam.Screens;

import java.util.Locale;

import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.MusicJam.Station.StationProtocol;
import com.retrotechie.resources.SongManager;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The radio front panel, opened by <code>/jamcraft</code> with no subcommand.
 *
 * <p>Everything here is drawn rather than textured, so the mod does not have to ship or load any
 * image assets. The layout is a fixed size panel centred on screen: positions are all offsets from
 * its top left corner, which is why the constants below are grouped in draw order.
 */
public class RadioScreen extends Screen {

	//Panel box.
	private static final int PANEL_WIDTH = 256;
	private static final int PANEL_HEIGHT = 162;
	private static final int PADDING = 10;

	//Offsets from the top of the panel, in the order they appear going down.
	private static final int TITLE_Y = 8;
	private static final int DISPLAY_Y = 22;
	private static final int DISPLAY_HEIGHT = 48;
	private static final int BUTTONS_Y = 78;
	private static final int SLIDER_Y = 104;
	private static final int DONE_Y = 132;

	private static final int ROW_HEIGHT = 20;
	private static final int BUTTON_GAP = 6;

	//ARGB. The display is deliberately a different palette from the case so it reads as a screen.
	private static final int CASE_FILL = 0xE8121216;
	private static final int CASE_EDGE = 0xFF3C3C46;
	private static final int DISPLAY_FILL = 0xFF081A16;
	private static final int DISPLAY_EDGE = 0xFF1E463C;
	private static final int DISPLAY_TEXT = 0xFF57E0B4;
	//Bright enough to clear 4.5:1 against DISPLAY_FILL. A darker green looked better but left the
	//labels at about 3.6:1, which is unreadable for anyone who needs the contrast.
	private static final int DISPLAY_LABEL = 0xFF46B894;
	private static final int TITLE_TEXT = 0xFFE8E8F0;

	//The band that fills up behind the song title as it plays. Dark enough that DISPLAY_TEXT still
	//clears 4.5:1 on top of it, light enough to read as a filled bar against DISPLAY_FILL.
	private static final int PROGRESS_FILL = 0xFF13483B;
	private static final int PROGRESS_EDGE = 0xFF2E8C72;
	private static final int PROGRESS_Y = 16;
	private static final int PROGRESS_HEIGHT = 13;

	//The level meter to the right of the NOW PLAYING label.
	private static final int METER_BARS = 7;
	private static final int METER_BAR_WIDTH = 2;
	private static final int METER_BAR_GAP = 1;
	private static final int METER_HEIGHT = 7;

	private Button playPause;
	private Button skip;

	public RadioScreen() {
		super(Component.literal("JamCraft Radio"));
	}

	/** Asks for the radio to open on the next client tick. See ScreenOpener for why. */
	public static void request() {
		ScreenOpener.request(RadioScreen::new);
	}

	//Music is the whole point, so pausing the game (and with it the sound engine's ticking) would
	//be actively unhelpful. Vanilla screens return true here.
	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		int left = panelLeft();
		int top = panelTop();
		int inner = PANEL_WIDTH - PADDING * 2;
		int half = (inner - BUTTON_GAP) / 2;

		playPause = addRenderableWidget(Button.builder(Component.empty(), button -> togglePause())
				.bounds(left + PADDING, top + BUTTONS_Y, half, ROW_HEIGHT)
				.build());

		skip = addRenderableWidget(Button.builder(Component.literal("Skip"), button -> {
					//In a station the song belongs to everyone, so the server decides. The choice
					//of packet is a guess at this player's role; the server checks it again.
					if(StationClient.isActive()) {
						StationClient.send(StationProtocol.Message.of(
								StationClient.role().canSkip() ? "skip" : "requestSkip"));
					} else {
						SongManager.skipSong();
					}

					//The queue may have emptied, so the buttons need to catch up right away rather
					//than on the next tick.
					refreshControls();
				})
				.bounds(left + PADDING + half + BUTTON_GAP, top + BUTTONS_Y, half, ROW_HEIGHT)
				.build());

		addRenderableWidget(new JamVolumeSlider(left + PADDING, top + SLIDER_Y, inner, ROW_HEIGHT));

		//Three across the bottom row rather than two, which is why this one is thirds and the
		//buttons above are halves.
		int third = (inner - BUTTON_GAP * 2) / 3;

		//Opening a screen from another screen is direct: there is no chat screen about to close
		//over the top of it, which is the problem ScreenOpener exists for.
		addRenderableWidget(Button.builder(Component.literal("Search"),
						button -> this.minecraft.gui.setScreen(new SearchScreen()))
				.bounds(left + PADDING, top + DONE_Y, third, ROW_HEIGHT)
				.build());

		addRenderableWidget(Button.builder(Component.literal("Stations"),
						button -> this.minecraft.gui.setScreen(new StationBrowseScreen()))
				.bounds(left + PADDING + third + BUTTON_GAP, top + DONE_Y, third, ROW_HEIGHT)
				.build());

		addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
				.bounds(left + PADDING + (third + BUTTON_GAP) * 2, top + DONE_Y,
						inner - (third + BUTTON_GAP) * 2, ROW_HEIGHT)
				.build());

		refreshControls();
	}

	//A song can end, or start, while the screen is open, so the controls cannot be set just once.
	@Override
	public void tick() {
		refreshControls();
	}

	private void togglePause() {
		if(SongManager.paused) {
			SongManager.resumeSong();
		} else {
			SongManager.pauseSong();
		}

		refreshControls();
	}

	private void refreshControls() {
		boolean live = SongManager.hasChannel();

		playPause.setMessage(Component.literal(SongManager.paused ? "Resume" : "Pause"));
		//Pausing needs an open channel. It only ever silences your own copy, so in a station it
		//puts you behind everyone else rather than pausing the station.
		playPause.active = live;

		if(StationClient.isActive()) {
			//A member cannot skip, only ask, and the label should not pretend otherwise.
			skip.setMessage(Component.literal(StationClient.role().canSkip() ? "Skip" : "Request skip"));
			skip.active = !StationClient.nowPlaying().isBlank();
			return;
		}

		skip.setMessage(Component.literal("Skip"));
		//Skipping also accepts a song that is still starting up.
		skip.active = live || SongManager.isStarting();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		int left = panelLeft();
		int top = panelTop();

		graphics.fill(left, top, left + PANEL_WIDTH, top + PANEL_HEIGHT, CASE_FILL);
		graphics.outline(left, top, PANEL_WIDTH, PANEL_HEIGHT, CASE_EDGE);
		graphics.centeredText(font, getTitle(), left + PANEL_WIDTH / 2, top + TITLE_Y, TITLE_TEXT);

		drawDisplay(graphics, left, top);

		//Widgets last so the buttons and slider sit on top of the case.
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
	}

	private void drawDisplay(GuiGraphicsExtractor graphics, int left, int top) {
		int x1 = left + PADDING;
		int y1 = top + DISPLAY_Y;
		int x2 = left + PANEL_WIDTH - PADDING;
		int y2 = y1 + DISPLAY_HEIGHT;

		graphics.fill(x1, y1, x2, y2, DISPLAY_FILL);
		graphics.outline(x1, y1, x2 - x1, y2 - y1, DISPLAY_EDGE);

		int textLeft = x1 + 6;
		int textWidth = (x2 - 6) - textLeft;

		//Flat text with no shadow, so it reads as a lit panel rather than a floating label.
		//Kept clear of the meter on the right, which is why the heading is fitted rather than
		//given the whole display width.
		int meterLeft = x2 - 6 - (METER_BARS * (METER_BAR_WIDTH + METER_BAR_GAP) - METER_BAR_GAP);
		graphics.text(font, Component.literal(fit(heading(), meterLeft - textLeft - 4)), textLeft, y1 + 6, DISPLAY_LABEL, false);
		drawMeter(graphics, x2 - 6, y1 + 7);

		//Behind the title, so the title reads as sitting on top of the filling bar.
		drawProgress(graphics, x1 + 3, y1 + PROGRESS_Y, x2 - 3);

		Song song = SongManager.current();
		String title = song == null ? "nothing queued" : song.getSongTitle();
		graphics.text(font, Component.literal(fit(title, textWidth)), textLeft, y1 + 19, DISPLAY_TEXT, false);

		graphics.text(font, Component.literal(status()), textLeft, y1 + 33, DISPLAY_LABEL, false);

		String tail = tail();
		graphics.text(font, Component.literal(tail), x2 - 6 - font.width(tail), y1 + 33, DISPLAY_LABEL, false);
	}

	//In a station the panel belongs to that station, so it says whose it is and what you are.
	private String heading() {
		if(!StationClient.isActive()) {
			return "NOW PLAYING";
		}

		return (StationClient.hostName() + "'S RADIO - " + StationClient.role().display()).toUpperCase(Locale.ROOT);
	}

	//The queue length, and how many people have asked for this song to go.
	private String tail() {
		if(!StationClient.isActive()) {
			return SongManager.queued() + " queued";
		}

		String text = StationClient.queue().size() + " queued";
		int requests = StationClient.skipRequests();

		//Only worth the space once somebody has actually asked.
		if(requests > 0) {
			text += " - " + requests + " skip";
		}

		return text;
	}

	/**
	 * Fills the title row from the left as the song plays.
	 *
	 * <p>Drawn from {@link SongManager#progress()}, which is -1 whenever there is nothing to
	 * measure: nothing playing, or a live stream that genuinely has no length. In that case the
	 * row is simply left empty rather than showing a bar stuck at zero.
	 */
	private void drawProgress(GuiGraphicsExtractor graphics, int left, int top, int right) {
		float progress = SongManager.progress();

		if(progress < 0.0F) {
			return;
		}

		int filled = Math.round((right - left) * progress);

		if(filled <= 0) {
			return;
		}

		graphics.fill(left, top, left + filled, top + PROGRESS_HEIGHT, PROGRESS_FILL);
		//A brighter leading edge, so the position stays readable when the fill is nearly the same
		//shade as the display behind it.
		graphics.fill(left + filled - 1, top, left + filled, top + PROGRESS_HEIGHT, PROGRESS_EDGE);
	}

	/**
	 * A row of bars that rise and fall while a song plays, and sit flat otherwise. This is
	 * decoration driven by the clock, not a reading of the actual audio: the PCM is handed straight
	 * to OpenAL without the mod ever looking at the samples, so there are no real levels to show.
	 */
	private void drawMeter(GuiGraphicsExtractor graphics, int right, int bottom) {
		boolean live = SongManager.hasChannel() && !SongManager.paused;
		int span = METER_BAR_WIDTH + METER_BAR_GAP;
		int left = right - (METER_BARS * span - METER_BAR_GAP);
		long now = System.currentTimeMillis();

		for(int bar = 0; bar < METER_BARS; bar++) {
			int height = 1;

			if(live) {
				//Each bar is offset along the same wave, which is what makes it look like it is
				//moving sideways rather than all pulsing together.
				double phase = now / 140.0D + bar * 0.7D;
				height = 1 + (int) ((Math.sin(phase) * 0.5D + 0.5D) * (METER_HEIGHT - 1));
			}

			int x = left + bar * span;
			graphics.fill(x, bottom - height, x + METER_BAR_WIDTH, bottom, live ? DISPLAY_TEXT : DISPLAY_LABEL);
		}
	}

	private String status() {
		if(SongManager.isStarting()) {
			return "TUNING IN";
		}

		if(!SongManager.hasChannel()) {
			return "OFF AIR";
		}

		String state = SongManager.paused ? "PAUSED" : "ON AIR";
		Song song = SongManager.current();
		int elapsed = SongManager.elapsed();

		//Only worth a clock when there is a length to count towards.
		if(song == null || song.getDuration() <= 0 || elapsed < 0) {
			return state;
		}

		return state + "  " + clock(elapsed) + " / " + clock(song.getDuration());
	}

	private static String clock(int seconds) {
		return String.format("%d:%02d", seconds / 60, seconds % 60);
	}

	//Song titles are arbitrary length, and the display has a hard edge.
	private String fit(String text, int maxWidth) {
		if(font.width(text) <= maxWidth) {
			return text;
		}

		return font.plainSubstrByWidth(text, maxWidth - font.width("...")) + "...";
	}

	private int panelLeft() {
		return (this.width - PANEL_WIDTH) / 2;
	}

	private int panelTop() {
		return (this.height - PANEL_HEIGHT) / 2;
	}
}
