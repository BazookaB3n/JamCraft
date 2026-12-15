package com.retrotechie.MusicJam.Commands;

import java.util.function.Consumer;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongRuntime;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;

public class Play {
	public static void register(CommandRegistry registry) {
		Consumer<String[]> action = (args) -> {
			if(args.length == 0) {
				MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Please enter a link, or a result number from /jamcraft search!"));
				return;
			}

			//A bare number picks one of the results from the last "/jamcraft search".
			if(Search.tryPlayResult(args[0])) {
				return;
			}

			//No link check on purpose: yt-dlp handles far more sites than YouTube.
			SongRuntime.streamSong(args[0]);
		};

		//Two names, one behaviour: "play" is what search results tell you to type, "stream" is
		//what it actually does now that nothing is downloaded.
		registry.register(new Command("play", "Streams a song from a link, or a number from /jamcraft search.", action));
		registry.register(new Command("stream", "Same as play.", action));
	}
}
