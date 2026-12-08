package com.orbitclient.social;

import java.util.Locale;
import java.util.Set;

/**
 * Well-known public servers: the only addresses shown to friends. Any other server (a friend's own, a small or
 * private one, a bare IP) shows as "a server", and friends ask to join instead of seeing the address.
 * The same list is in Orbit Launcher (src/js/public-servers.js and core/discord.rs): change all three together.
 */
public final class PublicServers {
	private static final Set<String> KNOWN = Set.of(
		"hypixel.net", "minemen.club", "cubecraft.net", "wynncraft.com", "2b2t.org", "mineplex.com", "manacube.com",
		"pika-network.net", "jartexnetwork.com", "blocksmc.com", "minehut.com", "minehut.gg", "mccentral.org",
		"purpleprison.org", "lemoncloud.net", "herobrine.org", "oplegends.com", "extremecraft.net", "earthmc.net",
		"mineclub.com", "hoplite.gg", "universocraft.com", "gommehd.net", "invadedlands.net", "munchymc.com",
		"minearcade.org");

	private PublicServers() {
	}

	/** The host to show ("mc.hypixel.net" for "MC.Hypixel.net:25565") when it's a well-known public server, else null. */
	public static String shown(String address) {
		if (address == null) return null;
		String host = address.trim().toLowerCase(Locale.ROOT);
		int colon = host.lastIndexOf(':');
		if (colon > 0 && host.indexOf(':') == colon) host = host.substring(0, colon);
		if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
		for (String known : KNOWN) {
			if (host.equals(known) || host.endsWith("." + known)) return host;
		}
		return null;
	}
}
