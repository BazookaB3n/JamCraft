package com.retrotechie.resources;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.retrotechie.MusicJam.MainJam;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;

/**
 * Finds the two external programs JamCraft plays audio with, and disables the mod when they are
 * not there.
 *
 * <p>Neither is shipped inside the mod jar, on purpose:
 *
 * <ul>
 * <li><b>ffmpeg</b> is distributed under the GPL (and some builds under licences that forbid
 * redistribution entirely). Bundling it would put the obligations of whichever build happened to
 * be packaged onto this mod and everyone who passes it on. Finding a copy the player already has
 * avoids the question completely.</li>
 * <li><b>yt-dlp</b> is placed by the player, deliberately. The mod has no downloader and never
 * fetches anything: what it runs is a program the player chose to put there.</li>
 * </ul>
 *
 * <p>JamCraft is an independent project. It is not affiliated with, endorsed by, or connected to
 * the yt-dlp project or the FFmpeg project, and neither of them supports it.
 */
public class Tools {

	public static final String YTDLP_NAME = "yt-dlp";
	public static final String FFMPEG_NAME = "ffmpeg";

	public static final String YTDLP_SITE = "https://github.com/yt-dlp/yt-dlp/releases";
	public static final String FFMPEG_SITE = "https://ffmpeg.org/download.html";

	//Ten seconds, because the message is the only warning and it is easy to miss.
	private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(10000L);

	private static final boolean WINDOWS = MainJam.os.contains("win");

	//Set once on startup so the answer cannot change mid-session and leave half the mod working.
	private static boolean checked = false;
	private static boolean announced = false;

	/** Looks for both programs and records where they are. Safe to call before the game is up. */
	public static void locate() {
		if(checked) {
			return;
		}

		checked = true;

		MainJam.pathToYTDLP = find(YTDLP_NAME);
		MainJam.pathToFFMPEG = find(FFMPEG_NAME);

		report(YTDLP_NAME, MainJam.pathToYTDLP);
		report(FFMPEG_NAME, MainJam.pathToFFMPEG);
	}

	/** True when everything needed to play audio is present. */
	public static boolean available() {
		return MainJam.pathToYTDLP != null && MainJam.pathToFFMPEG != null;
	}

	/**
	 * Copies a started tool's error output into the game log, line by line, on a daemon thread.
	 *
	 * <p>Use this instead of <code>Redirect.INHERIT</code>. Inheriting hands the tool whatever stderr
	 * the game itself was given, and under a launcher (CurseForge at least) that is a pipe nobody
	 * reads once the game is up. yt-dlp died on its first write to it, so a stream buffered 0 KiB in
	 * about a second, and the error explaining why went nowhere either. Read here, it cannot break
	 * and it ends up in latest.log.
	 */
	public static void logErrors(Process process, String name) {
		Thread reader = new Thread(() -> {
			try (BufferedReader in = new BufferedReader(
					new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
				String line;

				while((line = in.readLine()) != null) {
					if(!line.isBlank()) {
						MainJam.LOGGER.warn("[{}] {}", name, line);
					}
				}
			} catch (IOException e) {
				//The process was killed, which is how a skipped song ends.
			}
		}, "JamCraft-" + name + "-log");

		reader.setDaemon(true);
		reader.start();
	}

	/**
	 * Shows the one startup warning, if there is anything to warn about.
	 *
	 * <p>Called from the client tick rather than from mod initialisation, because toasts need a
	 * Gui and there is not one yet while mods are being loaded.
	 */
	public static void announceIfMissing(Minecraft client) {
		if(announced || available() || client.gui == null) {
			return;
		}

		announced = true;

		SystemToast.addOrUpdate(client.gui.toastManager(), TOAST,
				Component.literal(ChatFormatting.RED + "JamCraft disabled"),
				Component.literal(missingName() + " was not found"));

		//The toast has room for one short line, so the detail goes to the log where it can be read.
		MainJam.LOGGER.warn("JamCraft is disabled: {} was not found. Put it in {}, or anywhere on your PATH.",
				missingName(), modsFolder());
		MainJam.LOGGER.warn("yt-dlp: {}   ffmpeg: {}", YTDLP_SITE, FFMPEG_SITE);
		MainJam.LOGGER.warn("JamCraft is not affiliated with the yt-dlp or FFmpeg projects.");
	}

	/**
	 * Explains the situation in chat, for someone who ran a command and got nothing.
	 *
	 * <p>The startup toast is easy to miss, and a command that silently does nothing is worse than
	 * one that says why, so this is the one place the mod speaks up after being disabled.
	 */
	public static void explain() {
		for(Component line : instructions()) {
			MessageHelper.sendAlways(line);
		}
	}

	private static List<Component> instructions() {
		List<Component> lines = new ArrayList<>();

		lines.add(Component.literal(ChatFormatting.DARK_RED + "JamCraft is disabled: " + missingName() + " was not found."));

		if(MainJam.pathToYTDLP == null) {
			lines.add(Component.literal(ChatFormatting.GRAY + "Put the " + ChatFormatting.WHITE + executableName(YTDLP_NAME)
					+ ChatFormatting.GRAY + " file in your mods folder, then restart the game."));
			lines.add(link("Download yt-dlp", YTDLP_SITE));
		}

		if(MainJam.pathToFFMPEG == null) {
			lines.add(Component.literal(ChatFormatting.GRAY + "ffmpeg can go in the mods folder too, or anywhere on your PATH"
					+ " (most package managers install it there already)."));
			lines.add(link("Download ffmpeg", FFMPEG_SITE));
		}

		//Said plainly, because the mod runs these programs but has nothing to do with them.
		lines.add(Component.literal(ChatFormatting.DARK_GRAY
				+ "JamCraft is an independent project and is not affiliated with, endorsed by, or connected to"
				+ " the yt-dlp or FFmpeg projects."));

		return lines;
	}

	private static Component link(String label, String url) {
		return Component.literal(ChatFormatting.DARK_AQUA + label + ": " + url)
				.withStyle(style -> style
						.withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))
						.withUnderlined(true));
	}

	private static String missingName() {
		if(MainJam.pathToYTDLP == null && MainJam.pathToFFMPEG == null) {
			return "yt-dlp and ffmpeg";
		}

		return MainJam.pathToYTDLP == null ? YTDLP_NAME : FFMPEG_NAME;
	}

	//--- looking ------------------------------------------------------------------------------

	/**
	 * The first copy of a program that can be found, or null.
	 *
	 * <p>The mods folder is checked first because that is where players are told to put yt-dlp.
	 * PATH is checked last and is what makes an ffmpeg installed by a package manager just work.
	 */
	private static String find(String name) {
		for(Path folder : searchFolders()) {
			for(String fileName : fileNames(name)) {
				Path candidate = folder.resolve(fileName);

				if(usable(candidate)) {
					return candidate.toAbsolutePath().toString();
				}
			}
		}

		return onPath(name);
	}

	private static List<Path> searchFolders() {
		Path gameDir = FabricLoader.getInstance().getGameDir();

		return List.of(
				modsFolder(),
				//Where older versions of the mod unpacked their bundled copies, so an existing
				//install keeps working without the player moving anything.
				gameDir.resolve("jamcraft"),
				FabricLoader.getInstance().getConfigDir());
	}

	private static Path modsFolder() {
		return FabricLoader.getInstance().getGameDir().resolve("mods");
	}

	//Windows needs the extension; everywhere else the bare name is what releases are called.
	private static List<String> fileNames(String name) {
		return WINDOWS ? List.of(name + ".exe", name) : List.of(name, name + ".exe");
	}

	private static String executableName(String name) {
		return fileNames(name).get(0);
	}

	private static String onPath(String name) {
		String path = System.getenv("PATH");

		if(path == null || path.isBlank()) {
			return null;
		}

		for(String folder : path.split(File.pathSeparator)) {
			if(folder.isBlank()) {
				continue;
			}

			for(String fileName : fileNames(name)) {
				try {
					Path candidate = Path.of(folder.trim(), fileName);

					if(usable(candidate)) {
						return candidate.toAbsolutePath().toString();
					}
				} catch (RuntimeException e) {
					//A PATH entry does not have to be a legal path. Skip it rather than fail.
					MainJam.LOGGER.debug("Ignoring an unusable PATH entry: {}", folder, e);
				}
			}
		}

		return null;
	}

	private static boolean usable(Path candidate) {
		if(!Files.isRegularFile(candidate)) {
			return false;
		}

		//A file dragged out of an archive on Linux or macOS often arrives without the executable
		//bit, which would otherwise look exactly like the program not being there at all.
		if(!WINDOWS && !Files.isExecutable(candidate)) {
			if(!candidate.toFile().setExecutable(true)) {
				MainJam.LOGGER.warn("{} is not executable, and the bit could not be set", candidate);
				return false;
			}

			MainJam.LOGGER.info("Marked {} executable", candidate);
		}

		return true;
	}

	private static void report(String name, String found) {
		if(found == null) {
			MainJam.LOGGER.warn("{} was not found", name);
		} else {
			MainJam.LOGGER.info("Using {} from {}", name, found);
		}
	}
}
