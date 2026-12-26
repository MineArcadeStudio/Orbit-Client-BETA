package com.orbitclient.social;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ask to join: for a friend on a server that isn't shown (not a well-known public one, see PublicServers), you ask
 * through your chat with them, and if they say yes their game sends the address to you alone. Sent as chat
 * messages, like GIFs, so it works through the friends server as it is, and the same way in Orbit Launcher:
 * "[join-ask]", then "[join-invite:address]" or "[join-decline]". An invite only counts as the answer to your own
 * ask, and Friends shows the address next to the Join button.
 */
public final class JoinRequests {
	public static final String ASK = "[join-ask]", DECLINE = "[join-decline]";
	private static final Pattern INVITE = Pattern.compile("\\[join-invite:([A-Za-z0-9._:\\[\\]\\-]{1,100})\\]");
	/** How long an ask or an invite stays open. */
	private static final long OPEN_MS = 15 * 60_000L;

	private JoinRequests() {
	}

	public static boolean isAsk(String text) {
		return text.strip().equals(ASK);
	}

	public static boolean isDecline(String text) {
		return text.strip().equals(DECLINE);
	}

	/** The address in an invite, or null. */
	public static String inviteAddress(String text) {
		Matcher m = INVITE.matcher(text.strip());
		return m.matches() ? m.group(1) : null;
	}

	public static boolean isToken(String text) {
		return isAsk(text) || isDecline(text) || inviteAddress(text) != null;
	}

	/** What a join message says in the chat and in notifications; null when it's an ordinary message. */
	public static String describe(String text, boolean mine) {
		if (isAsk(text)) return mine ? "You asked to join" : "Asked to join you";
		if (isDecline(text)) return mine ? "You said not right now" : "Can't take you right now";
		if (inviteAddress(text) != null) return mine ? "You let them join" : "Let you join their server";
		return null;
	}

	/** Asks this friend to let you join their server. */
	public static void ask(UUID friend, Consumer<String> done) {
		Friends.message(friend, ASK, done);
	}

	/** Says yes: sends this friend the address of the server you're on. */
	public static void accept(UUID friend, Consumer<String> done) {
		Minecraft mc = Minecraft.getInstance();
		ServerData data = mc.getCurrentServer();
		if (mc.level == null || mc.getSingleplayerServer() != null || data == null || data.isRealm()) {
			done.accept("Join a server first, then let them in");
			return;
		}
		String address = data.ip.trim();
		if (!address.matches("[A-Za-z0-9._:\\[\\]\\-]{1,100}")) {
			done.accept("This server's address can't be shared");
			return;
		}
		Friends.message(friend, "[join-invite:" + address + "]", done);
	}

	public static void decline(UUID friend, Consumer<String> done) {
		Friends.message(friend, DECLINE, done);
	}

	/** Whether this friend asked to join you and you haven't answered yet (in the last 15 minutes). */
	public static boolean asked(UUID friend) {
		Friends.Message last = lastJoinMessage(friend);
		return last != null && !last.from().equals(Friends.me()) && isAsk(last.text()) && recent(last);
	}

	/** Whether you asked this friend and they haven't answered yet. */
	public static boolean waiting(UUID friend) {
		Friends.Message last = lastJoinMessage(friend);
		return last != null && last.from().equals(Friends.me()) && isAsk(last.text()) && recent(last);
	}

	/**
	 * The address this friend let you join with, if their answer was yes (in the last 15 minutes); else null. An
	 * invite you never asked for is ignored, so nobody can send you to a server of their choice.
	 */
	public static String invite(UUID friend) {
		Friends.Message last = lastJoinMessage(friend);
		UUID me = Friends.me();
		if (last == null || last.from().equals(me) || !recent(last)) return null;
		String address = inviteAddress(last.text());
		if (address == null) return null;
		List<Friends.Message> chat = Friends.chat(friend);
		for (int i = chat.lastIndexOf(last) - 1; i >= 0; i--) {
			Friends.Message m = chat.get(i);
			if (m.from().equals(me) && isToken(m.text())) return isAsk(m.text()) && last.time() - m.time() < OPEN_MS ? address : null;
		}
		return null;
	}

	private static Friends.Message lastJoinMessage(UUID friend) {
		List<Friends.Message> chat = Friends.chat(friend);
		for (int i = chat.size() - 1; i >= 0; i--) {
			if (isToken(chat.get(i).text())) return chat.get(i);
		}
		return null;
	}

	private static boolean recent(Friends.Message m) {
		return System.currentTimeMillis() - m.time() < OPEN_MS;
	}
}
