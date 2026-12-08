package com.orbitclient.social;

import com.orbitclient.OrbitClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

/**
 * Logs a line whenever you go somewhere else: the menus, a singleplayer world, Realms or a server. Orbit Launcher
 * reads the game's log for "[Orbit presence]" to keep your Discord status on where you are now (vanilla logs a
 * line when you join a server but nothing when you leave one).
 */
public final class Whereabouts {
	public static final String MARKER = "[Orbit presence] ";
	private static String last;

	private Whereabouts() {
	}

	public static void tick(Minecraft mc) {
		String now = where(mc);
		if (!now.equals(last)) {
			last = now;
			OrbitClient.LOGGER.info(MARKER + now);
		}
	}

	private static String where(Minecraft mc) {
		if (mc.level == null) return "menus";
		if (mc.getSingleplayerServer() != null) return "singleplayer";
		ServerData data = mc.getCurrentServer();
		if (data == null) return "server";
		if (data.isRealm()) return "realms";
		String ip = data.ip.trim();
		return ip.matches("[A-Za-z0-9._:\\[\\]\\-]{1,100}") ? "server " + ip : "server";
	}
}
