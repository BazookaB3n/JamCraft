package com.retrotechie.MusicJam.Commands;

import com.retrotechie.MusicJam.Utilities.Command;
import com.retrotechie.MusicJam.Utilities.CommandRegistry;
import com.retrotechie.resources.JamConfig;
import com.retrotechie.resources.MessageHelper;
import com.retrotechie.resources.SongManager;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.ChatFormatting;

public class Config {
	public static void register(CommandRegistry registry) {
		Command config = new Command("config", "Shows JamCraft's settings, or switches between gui and chat mode.", (args) -> {
			//Everything here goes out on the always channel: it is the answer to a direct
			//question, and in GUI mode the status channel is silent.
			if(args.length > 0) {
				switch(args[0].toLowerCase()) {
					case "gui", "chat" -> setMode(args[0]);
					case "relay" -> setRelay(args);
					case "token" -> setToken(args);
					default -> MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
							+ "Try config gui, config chat, config relay <address|default|none>, or config token <secret>."));
				}

				return;
			}

			show();
		});
		registry.register(config);
	}

	//Volume and shuffle already have their own commands and the radio screen, so the only setting
	//that needs changing from here is the one that decides which of those you can see.
	private static void setMode(String arg) {
		boolean gui;

		if(arg.equalsIgnoreCase("gui")) {
			gui = true;
		} else if(arg.equalsIgnoreCase("chat")) {
			gui = false;
		} else {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED + "Use /jamcraft config gui, /jamcraft config chat, or /jamcraft config on its own."));
			return;
		}

		JamConfig.get().guiMode = gui;
		JamConfig.save();

		MessageHelper.sendAlways(Component.literal(gui
				? ChatFormatting.DARK_AQUA + "GUI mode is on. Chat stays quiet, run /jamcraft to open the radio."
				: ChatFormatting.DARK_AQUA + "Chat mode is on. The screens are off and everything is reported here."));
	}

	//Where relayed stations go. Blank turns the relay transport off again.
	private static void setRelay(String[] args) {
		//A config file written before the built in relay existed still holds the old address, and
		//this is how it gets put back without hand editing the file.
		if(args.length >= 2 && args[1].equalsIgnoreCase("default")) {
			JamConfig.get().relayUrl = JamConfig.DEFAULT_RELAY;
			JamConfig.save();
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA
					+ "Relay set back to " + JamConfig.DEFAULT_RELAY));
			return;
		}

		if(args.length < 2 || args[1].equalsIgnoreCase("none")) {
			JamConfig.get().relayUrl = "";
			JamConfig.save();
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "Relay cleared."));
			return;
		}

		String url = args[1].trim();

		if(!url.startsWith("wss://") && !url.startsWith("ws://")) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_RED
					+ "A relay address starts with wss:// (or ws:// for local testing)."));
			return;
		}

		JamConfig.get().relayUrl = url;
		JamConfig.save();

		MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA + "Relay set to " + url));

		//Station messages are encrypted either way, but ws:// leaves the routing (and the fact
		//that you are connected at all) visible to anything between here and the relay.
		if(url.startsWith("ws://")) {
			MessageHelper.sendAlways(Component.literal(ChatFormatting.GOLD
					+ "That address is not encrypted in transit. Use wss:// for anything outside your own network."));
		}
	}

	private static void setToken(String[] args) {
		JamConfig.get().relayToken = args.length < 2 || args[1].equalsIgnoreCase("none") ? "" : args[1].trim();
		JamConfig.save();

		MessageHelper.sendAlways(Component.literal(ChatFormatting.DARK_AQUA
				+ (JamConfig.get().token().isBlank() ? "Relay token cleared." : "Relay token saved.")));
	}

	//Three short lines. How to change each setting lives in its hover text, and clicking a value
	//puts that command in the chat box, so none of it has to be spelled out here.
	private static void show() {
		JamConfig config = JamConfig.get();
		boolean gui = config.guiMode;

		MessageHelper.sendAlways(Component.literal(ChatFormatting.GRAY + "=== " + ChatFormatting.DARK_AQUA + "JamCraft settings"
				+ ChatFormatting.GRAY + " === " + ChatFormatting.DARK_GRAY + "(click to change)"));

		MessageHelper.sendAlways(Component.empty()
				.append(setting("Mode", gui ? "gui" : "chat", "/jamcraft config " + (gui ? "chat" : "gui"),
						gui ? "Switch to chat mode: no screens, everything in chat" : "Switch to GUI mode: the radio screen, a quiet chat"))
				.append(setting("   Volume", SongManager.getVolume() + "%", "/jamcraft volume ", "Set a volume from 0 to 100"))
				.append(setting("   Shuffle", SongManager.shuffle ? "on" : "off", "/jamcraft shuffle", "Turn shuffle " + (SongManager.shuffle ? "off" : "on"))));

		//The built in relay is the usual case, so it is named rather than printed in full.
		String relay = config.relayUrl.isBlank() ? "none"
				: config.relayUrl.equals(JamConfig.DEFAULT_RELAY) ? "default" : config.relayUrl;

		//Only a token the player set is worth mentioning. The built in relay always has one.
		if(!config.relayToken.isBlank()) {
			relay += " (own token)";
		}

		MessageHelper.sendAlways(Component.empty()
				.append(setting("Relay", relay, "/jamcraft config relay ", "Set a relay: an address, default, or none"))
				.append(Component.literal("   [open file]").withStyle(style -> style
						.withColor(ChatFormatting.DARK_AQUA)
						.withClickEvent(new ClickEvent.OpenFile(JamConfig.path()))
						.withHoverEvent(new HoverEvent.ShowText(Component.literal(JamConfig.path().toString()))))));
	}

	//"Name: value", where the value suggests the command that changes it.
	private static Component setting(String name, String value, String command, String hint) {
		return Component.literal(ChatFormatting.GRAY + name + ": ")
				.append(Component.literal(value).withStyle(style -> style
						.withColor(ChatFormatting.WHITE)
						.withClickEvent(new ClickEvent.SuggestCommand(command))
						.withHoverEvent(new HoverEvent.ShowText(Component.literal(hint)))));
	}

}
