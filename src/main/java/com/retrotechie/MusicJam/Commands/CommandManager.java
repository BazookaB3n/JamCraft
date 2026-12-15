package com.retrotechie.MusicJam.Commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;

import com.retrotechie.MusicJam.Screens.RadioScreen;
import com.retrotechie.MusicJam.Song;
import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;
import com.retrotechie.resources.Tools;

import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;



public class CommandManager {

	static boolean isRegistered = false;

	//What is the command name (what do you put after '/'?)
	static final String CMD_NAME = "jamcraft";
	static final String[] CMD_ALIASES = {"jc", "jam", "jcraft"};

	private static final String[] NO_ARGS = new String[0];

    static CommandRegistry registry = new CommandRegistry();

    public void registerSubcommands() {
        //Register all subcommands for overarching command
        Play.register(registry);
        Volume.register(registry);
        Pause.register(registry);
        Resume.register(registry);
        Config.register(registry);
        Shuffle.register(registry);
        Search.register(registry);
        Skip.register(registry);
        Station.register(registry);
        isRegistered = true;
    }

	//Hands every registered subcommand to Brigadier so they tab-complete like vanilla commands.
	public void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		if(!isRegistered) {
			registerSubcommands();
		}

		LiteralCommandNode<FabricClientCommandSource> root = dispatcher.register(buildCommand(CMD_NAME));

		//Add all possible Aliases to the dispatcher.
		for(String alias : CMD_ALIASES) {
			//redirect() forwards the subcommands, but it does NOT carry the root's own executes,
			//so a bare "/jc" would be an unknown command while "/jc play ..." worked. Copying the
			//root's command onto the alias is what makes the no-argument form work too.
			dispatcher.register(ClientCommands.literal(alias)
					.executes(root.getCommand())
					.redirect(root));
		}
	}

	private LiteralArgumentBuilder<FabricClientCommandSource> buildCommand(String name) {
		LiteralArgumentBuilder<FabricClientCommandSource> root = ClientCommands.literal(name)
				//No subcommand opens the radio front panel. In chat mode the screens are switched
				//off, so chat has to carry the same information instead.
				.executes(context -> {
					if(!Tools.available()) {
						Tools.explain();
						return 1;
					}

					if(JamConfig.get().guiMode) {
						//Cannot be opened from here directly, see RadioScreen.request().
						RadioScreen.request();
					} else {
						printStatus();
					}

					return 1;
				});

		for(Command command : registry.getCommands()) {
			root.then(ClientCommands.literal(command.getName())
					.executes(context -> run(command, NO_ARGS))
					.then(ClientCommands.argument("args", StringArgumentType.greedyString())
							.executes(context -> run(command, splitArgs(StringArgumentType.getString(context, "args"))))));
		}

		return root;
	}

	/**
	 * Chat mode's stand-in for the radio screen: what is playing, and what can be typed.
	 *
	 * <p>Sent on the always channel, because in chat mode this is the entire interface.
	 */
	private static void printStatus() {
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA + "JamCraft" + ChatFormatting.GRAY + " ==="));
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Now playing: " + ChatFormatting.WHITE + nowPlaying()));
		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "Volume: " + ChatFormatting.WHITE + SongManager.getVolume() + "%"
				+ ChatFormatting.GRAY + "   Queued: " + ChatFormatting.WHITE + SongManager.queued()
				+ ChatFormatting.GRAY + "   Shuffle: " + ChatFormatting.WHITE + (SongManager.shuffle ? "on" : "off")));

		for(Command command : registry.getCommands()) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "/" + CMD_NAME + " " + command.getName()
					+ ChatFormatting.GRAY + " - " + command.getDescription()));
		}
	}

	private static String nowPlaying() {
		Song song = SongManager.current();

		if(song == null) {
			return "nothing";
		}

		if(SongManager.isStarting()) {
			return song.getSongTitle() + " (starting)";
		}

		String state = SongManager.paused ? " (paused" : " (playing";
		int elapsed = SongManager.elapsed();

		//Only worth a clock when there is a length to count towards.
		if(elapsed >= 0 && song.getDuration() > 0) {
			state += " " + clock(elapsed) + "/" + clock(song.getDuration());
		}

		return song.getSongTitle() + state + ")";
	}

	private static String clock(int seconds) {
		return String.format("%d:%02d", seconds / 60, seconds % 60);
	}

	private static int run(Command command, String[] args) {
		//One gate for every subcommand. Without the two external programs nothing the mod does
		//can work, and a command that quietly did nothing would be worse than one that says why.
		if(!Tools.available()) {
			Tools.explain();
			return 1;
		}

		command.execute(args);
		return 1;
	}

	//Brigadier hands over the tail of the command as one string, the subcommands expect words.
	private static String[] splitArgs(String args) {
		String trimmed = args.trim();
		return trimmed.isEmpty() ? NO_ARGS : trimmed.split("\\s+");
	}
}
