package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Station.StationClient;
import com.retrotechie.MusicJam.Station.StationProtocol;
import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;

public class Skip {
	public static void register(CommandRegistry registry) {
		Command skip = new Command("skip", "Skips the song being played.", (args) -> {
			//In a station the song belongs to everyone, so the server decides. Which packet to
			//send is only a guess at what this player is allowed to do; the server checks it
			//again and replies itself either way.
			if(StationClient.isActive()) {
				StationClient.send(StationProtocol.Message.of(
						StationClient.role().canSkip() ? "skip" : "requestSkip"));
				return;
			}

			//Ask first, then report: a song that is still starting up counts, an empty queue does not.
			if(SongManager.skipSong()) {
				MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_AQUA + "♫ Song skipped! ♫"));
			} else {
				MessageHelper.sendChatMessage(Component.literal(ChatFormatting.DARK_RED + "There is nothing playing to skip!"));
			}
		});
		registry.register(skip);
	}
}
