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
import java.util.Locale;
import java.util.stream.Stream;

import com.retrotechie.MusicJam.MainJam;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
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

		//Launchers keep a separate game folder per instance, so which mods folder is meant is not
		//always obvious. This is the one it actually searched.
		lines.add(Component.literal(ChatFormatting.GRAY + "Your mods folder is " + ChatFormatting.WHITE + modsFolder()));

		for(String name : List.of(YTDLP_NAME, FFMPEG_NAME)) {
			for(Path miss : nearMisses(name)) {
				lines.add(Component.literal(ChatFormatting.GOLD + "Found " + miss.getFileName() + ", but " + whyNot(miss, name) + "."));
			}
		}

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

		//No exact name, so take a copy saved under another one. Only the player's own folders are
		//searched like this, never PATH.
		for(Path folder : searchFolders()) {
			for(Path candidate : startingWith(folder, name)) {
				if(isCopyOf(candidate, name) && usable(candidate)) {
					return candidate.toAbsolutePath().toString();
				}
			}
		}

		return onPath(name);
	}

	/**
	 * True for a program saved under a name other than the plain one: yt-dlp's own releases are
	 * called yt-dlp_x86.exe, yt-dlp_macos and yt-dlp_linux, a browser saves a second download as
	 * "yt-dlp (1).exe", and with Windows hiding extensions, renaming a file to yt-dlp.exe really
	 * makes it yt-dlp.exe.exe.
	 *
	 * <p>On Windows only an .exe counts, never a .bat or .cmd, which would be run through a shell.
	 * Elsewhere the name must have no extension at all, which rules out the archives (.zip,
	 * .tar.gz) that the programs are also downloaded as.
	 */
	private static boolean isCopyOf(Path candidate, String name) {
		String rest = candidate.getFileName().toString().toLowerCase(Locale.ROOT).substring(name.length());
		return WINDOWS ? rest.endsWith(".exe") : !rest.contains(".");
	}

	//Everything in folder whose name starts with name, in a fixed order, or nothing if the folder
	//does not exist.
	private static List<Path> startingWith(Path folder, String name) {
		try (Stream<Path> files = Files.list(folder)) {
			return files
					.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(name))
					.sorted()
					.toList();
		} catch (IOException e) {
			return List.of();
		}
	}

	//What the player put in place of a program that was not found, so they can be told why not.
	private static List<Path> nearMisses(String name) {
		List<Path> misses = new ArrayList<>();

		for(Path folder : searchFolders()) {
			misses.addAll(startingWith(folder, name));
		}

		return misses;
	}

	private static String whyNot(Path miss, String name) {
		if(Files.isDirectory(miss)) {
			return "it is a folder. The program is inside it"
					+ (name.equals(FFMPEG_NAME) ? ", in bin," : "") + " and has to go straight into the mods folder";
		}

		String file = miss.getFileName().toString().toLowerCase(Locale.ROOT);

		if(file.endsWith(".zip") || file.endsWith(".7z") || file.endsWith(".gz") || file.endsWith(".xz") || file.endsWith(".tar")) {
			return "it is an archive. Extract " + executableName(name) + " from it into the mods folder";
		}

		return WINDOWS ? "it is not an .exe" : "it is not something this system can run (expected " + executableName(name) + ")";
	}

	private static List<Path> searchFolders() {
		Path gameDir = FabricLoader.getInstance().getGameDir();

		return Stream.of(
				modsFolder(),
				//The usual place, for when the jar was loaded from somewhere else.
				gameDir.resolve("mods"),
				//Where older versions of the mod unpacked their bundled copies, so an existing
				//install keeps working without the player moving anything.
				gameDir.resolve("jamcraft"),
				FabricLoader.getInstance().getConfigDir())
				.distinct()
				.toList();
	}

	/**
	 * The folder JamCraft's own jar was loaded from, which is what "the mods folder" means to the
	 * player. It is not always the game folder's mods: Lunar Client, for one, loads Fabric mods
	 * from a profile folder of its own. A dev run loads the mod from a folder of classes rather
	 * than a jar, and gets the game folder's mods instead.
	 */
	private static Path modsFolder() {
		return FabricLoader.getInstance().getModContainer(MainJam.MODID)
				.map(mod -> mod.getOrigin())
				.filter(origin -> origin.getKind() == ModOrigin.Kind.PATH)
				.flatMap(origin -> origin.getPaths().stream().filter(Files::isRegularFile).findFirst())
				.map(jar -> jar.toAbsolutePath().getParent())
				.orElseGet(() -> FabricLoader.getInstance().getGameDir().resolve("mods"));
	}

	//Windows only runs a program with its extension. Everywhere else the bare name is what
	//releases are called.
	private static List<String> fileNames(String name) {
		return WINDOWS ? List.of(name + ".exe") : List.of(name);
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
			MainJam.LOGGER.warn("{} was not found. Looked in {}, then PATH.", name, searchFolders());

			for(Path miss : nearMisses(name)) {
				MainJam.LOGGER.warn("Not using {}: {}", miss, whyNot(miss, name));
			}
		} else {
			MainJam.LOGGER.info("Using {} from {}", name, found);
		}
	}
}
