package com.retrotechie.MusicJam;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.retrotechie.MusicJam.Commands.CommandManager;
import com.retrotechie.MusicJam.Screens.ScreenOpener;
import com.retrotechie.MusicJam.Screens.SoundOptionsHook;
import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.Tools;
import com.retrotechie.resources.SongManager;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;

public class MainJam implements ClientModInitializer
{
    public static final String MODID = "jamcraft";
    public static final String VERSION = FabricLoader.getInstance()
            .getModContainer(MODID)
            .map(container -> container.getMetadata().getVersion().getFriendlyString())
            .orElse("unknown");

    public static final Logger LOGGER = LoggerFactory.getLogger("JamCraft");

    //Where yt-dlp and ffmpeg were found on this machine, or null when they were not. Neither is
    //shipped with the mod and neither is ever downloaded by it, see Tools.
    public static String pathToYTDLP;
    public static String pathToFFMPEG;

	//Check OS type:
    public static String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);

    CommandManager manager = new CommandManager();

    @Override
    public void onInitializeClient() {
    	//Looks for yt-dlp and ffmpeg. Without both, the mod disables itself rather than failing
    	//later with a broken stream; the player is told once, by Tools.announceIfMissing below.
    	Tools.locate();

    	//Writes config/jamcraft.json on first launch, and applies the saved volume. Must come
    	//before anything can read a setting.
    	JamConfig.load();

    	manager.registerSubcommands();

    	//Client commands are dispatched by Brigadier and never leave the client.
    	ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> manager.register(dispatcher));

    	//Puts the mod's volume slider in with the other volumes in Options > Music & Sounds.
    	SoundOptionsHook.register();

    	//Listens for radio station state. The packets themselves are registered in JamCommon,
    	//which runs on both sides.
    	StationClient.register();

    	ClientTickEvents.END_CLIENT_TICK.register(client -> {
    		//A toast needs a Gui, and there is not one yet while mods are still loading, so the
    		//one startup warning waits until the game is actually up. Does nothing after the
    		//first time, and nothing at all when both programs were found.
    		Tools.announceIfMissing(client);

    		//Leaving a server first, so music is held before SongManager would try to pick it up.
    		StationClient.tick();
    		//JamCraft owns the sound channel it plays music on, so it has to advance its own queue.
    		SongManager.tick();
    		//A command cannot open a screen itself, so it leaves a request for this tick.
    		ScreenOpener.openIfRequested(client);
    	});

    	LOGGER.info("[{} {} - LOADING] Initializing {} On Version {}", MODID, VERSION, MODID, VERSION);
    }
}
