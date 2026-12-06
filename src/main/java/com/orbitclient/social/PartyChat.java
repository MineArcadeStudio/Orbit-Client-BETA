package com.orbitclient.social;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.orbitclient.cosmetics.CosmeticSync;
import com.orbitclient.voice.Ringtone;
import com.orbitclient.voice.VoiceLink;
import net.minecraft.client.Minecraft;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Party Chat (beta): voice calls with Orbit friends on any server, one to one or in a group of up to 8.
 * Calls are set up through the friends server (/party/...); the voice goes through its UDP relay (see VoiceLink).
 * Everything here is read and changed on the game thread; network calls run on one worker thread.
 *
 * <p>Windows only for now. The same account in Orbit Launcher is in the same party, and the server says which of
 * the two has the call's audio ({@code voice.device}). A call started in the launcher stays there when the game
 * starts: the game offers to move it here (the answer key, or MOVE CALL HERE in the Friends screen). If the
 * launcher closes, the server hands the call to the game by itself.
 */
public final class PartyChat {
	public static final int MAX_PARTY = 8;

	public record Member(UUID uuid, String name, int slot, boolean connected) {
	}

	public record Invite(String party, UUID from, String fromName, int members, long expiresAt) {
	}

	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "Orbit Party Chat");
		t.setDaemon(true);
		return t;
	});
	private static final long POLL_MS = 3000, FAST_POLL_MS = 1000, RETRY_MS = 10000;

	private static String partyId;
	private static List<Member> members = List.of();
	private static List<Friends.Person> ringing = List.of();
	private static List<Invite> invites = List.of();
	private static UUID account;
	private static long nextPoll;
	private static volatile boolean polling;
	private static boolean enabled;
	private static String voiceConfig = "";
	/** Which app has the call's audio: "game", "launcher", or "legacy" (a server from before devices). */
	private static String holder = "";
	/** The call we already said "your call is in the launcher" for. */
	private static String toldAbout;
	private static float ringVolume = 0.7f;
	/** When the current call started (for the timer), or 0. */
	private static long callStarted;
	private static final VoiceLink VOICE = new VoiceLink();
	/** Set by {@link #loadForTest}: no polling, and these voice slots show as talking. */
	private static java.util.Set<Integer> testTalking;

	private PartyChat() {
	}

	/** Party Chat needs Windows for now (beta). */
	public static boolean supported() {
		return System.getProperty("os.name", "").startsWith("Windows");
	}

	// ---------------------------------------------------------------- reading (game thread)

	public static boolean inParty() {
		return partyId != null;
	}

	public static List<Member> members() {
		return members;
	}

	public static List<Friends.Person> ringing() {
		return ringing;
	}

	public static List<Invite> invites() {
		return invites;
	}

	public static boolean inParty(UUID uuid) {
		for (Member m : members) if (m.uuid().equals(uuid)) return true;
		return false;
	}

	public static boolean isRinging(UUID uuid) {
		for (Friends.Person p : ringing) if (p.uuid().equals(uuid)) return true;
		return false;
	}

	/** Whether this member is talking right now (you included). */
	public static boolean talking(Member member) {
		if (testTalking != null) return testTalking.contains(member.slot());
		if (member.uuid().equals(Friends.me())) return VOICE.transmitting();
		return VOICE.speaking(member.slot());
	}

	/** "2:31" since the call started, or empty. */
	public static String callTime() {
		if (partyId == null || callStarted == 0) return "";
		long total = (System.currentTimeMillis() - callStarted) / 1000;
		long h = total / 3600, m = total % 3600 / 60, s = total % 60;
		return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
	}

	public static VoiceLink voice() {
		return VOICE;
	}

	/** Whether you're in a call whose audio is in Orbit Launcher right now (it can be moved here). */
	public static boolean callInLauncher() {
		return partyId != null && "launcher".equals(holder);
	}

	/** Ringtone volume, 0 (off) to 1; set from the Party Chat mod's settings. */
	public static void ringVolume(float volume) {
		ringVolume = volume;
	}

	/** Party Chat's own server (calls and voice), apart from the cosmetics and friends server. */
	static final String PARTY_SERVER = "https://party.minearcade.org";

	/** The Party Chat server; development runs can point it elsewhere with -PorbitPartyServer. */
	static String partyServer() {
		String test = net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment() ? System.getProperty("orbit.partyServer") : null;
		return test != null ? test : PARTY_SERVER;
	}

	// ---------------------------------------------------------------- polling

	/** Called every client tick; {@code on} is whether the Party Chat mod is enabled. */
	public static void tick(boolean on) {
		if (testTalking != null) return;
		Minecraft mc = Minecraft.getInstance();
		UUID me = mc.getUser().getProfileId();
		if (!me.equals(account) || on != enabled) {
			// Another account, or Party Chat switched off: leave quietly and forget everything.
			if (enabled && !on && partyId != null) leave(e -> {
			});
			account = me;
			enabled = on;
			clear();
			nextPoll = 0;
		}
		if (!on || !supported() || polling) return;
		long now = System.currentTimeMillis();
		if (now < nextPoll) return;
		String server = CosmeticSync.server();
		if (server == null) return;
		nextPoll = now + (partyId != null || !invites.isEmpty() || !ringing.isEmpty() ? FAST_POLL_MS : POLL_MS);
		polling = true;
		UUID who = account;
		WORKER.execute(() -> {
			JsonObject reply = null;
			try {
				reply = Friends.call(server, partyServer(), "/party/poll?device=game", null);
			} catch (Exception e) {
				// Shown as "reconnecting" by keeping the last state; try again a bit later.
			}
			JsonObject result = reply;
			mc.execute(() -> {
				polling = false;
				if (!who.equals(account)) return;
				if (result == null) {
					nextPoll = System.currentTimeMillis() + RETRY_MS;
					return;
				}
				apply(result);
			});
		});
	}

	private static void clear() {
		partyId = null;
		callStarted = 0;
		members = List.of();
		ringing = List.of();
		invites = List.of();
		voiceConfig = "";
		holder = "";
		VOICE.stop();
		Ringtone.stop();
	}

	private static void apply(JsonObject reply) {
		List<Invite> oldInvites = invites;
		JsonElement party = reply.get("party");
		String oldParty = partyId;
		if (party == null || party.isJsonNull()) {
			if (partyId != null) Friends.toast("Party Chat", "The call ended");
			partyId = null;
			members = List.of();
			ringing = List.of();
		} else {
			JsonObject p = party.getAsJsonObject();
			partyId = p.get("id").getAsString();
			List<Member> list = new ArrayList<>();
			for (JsonElement e : p.getAsJsonArray("members")) {
				JsonObject m = e.getAsJsonObject();
				list.add(new Member(UUID.fromString(m.get("uuid").getAsString()), m.get("name").getAsString(), m.get("slot").getAsInt(),
					m.get("connected").getAsBoolean()));
			}
			for (Member m : list) {
				if (!inParty(m.uuid()) && !members.isEmpty() && !m.uuid().equals(Friends.me()) && testTalking == null) Friends.toast("Party Chat", name(m.name()) + " joined the call");
			}
			members = List.copyOf(list);
			List<Friends.Person> ring = new ArrayList<>();
			for (JsonElement e : p.getAsJsonArray("ringing")) {
				JsonObject r = e.getAsJsonObject();
				ring.add(new Friends.Person(UUID.fromString(r.get("uuid").getAsString()), r.get("name").getAsString()));
			}
			ringing = List.copyOf(ring);
		}

		List<Invite> list = new ArrayList<>();
		long now = System.currentTimeMillis();
		for (JsonElement e : reply.getAsJsonArray("invites")) {
			JsonObject i = e.getAsJsonObject();
			JsonObject from = i.getAsJsonObject("from");
			list.add(new Invite(i.get("party").getAsString(), UUID.fromString(from.get("uuid").getAsString()), from.get("name").getAsString(),
				i.get("members").getAsInt(), now + i.get("expiresIn").getAsLong()));
		}
		invites = List.copyOf(list);
		if (partyId == null) callStarted = 0;
		else if (!partyId.equals(oldParty)) callStarted = System.currentTimeMillis();
		for (Invite invite : invites) {
			boolean isNew = oldInvites.stream().noneMatch(o -> o.party().equals(invite.party()));
			if (isNew && testTalking == null) Friends.toast("Party Chat", name(invite.fromName()) + " is calling you");
		}
		// The ringtone loops while a call is waiting to be answered.
		if (!invites.isEmpty() && testTalking == null && ringVolume > 0) Ringtone.play(ringVolume);
		else Ringtone.stop();

		// Voice: connect when this game has the call's audio, with the key the server handed out; stop when not.
		JsonElement voice = reply.get("voice");
		JsonObject v0 = null;
		holder = "";
		if (voice != null && !voice.isJsonNull()) {
			// The voice settings without "device", so moving the call doesn't look like a new connection.
			v0 = new JsonObject();
			holder = "legacy";
			for (java.util.Map.Entry<String, JsonElement> e : voice.getAsJsonObject().entrySet()) {
				if (e.getKey().equals("device")) holder = e.getValue().getAsString();
				else v0.add(e.getKey(), e.getValue());
			}
		}
		boolean here = "game".equals(holder) || "legacy".equals(holder);
		String config = v0 == null || !here ? "" : v0.toString();
		if (partyId != null && "launcher".equals(holder) && !partyId.equals(toldAbout) && testTalking == null) {
			toldAbout = partyId;
			Friends.toast("Party Chat", "Your call is in Orbit Launcher. Press " + answerKey() + " to move it here");
		}
		if (!config.equals(voiceConfig)) {
			voiceConfig = config;
			VOICE.stop();
			if (!config.isEmpty()) {
				JsonObject v = v0;
				if (v.get("port").getAsInt() > 0) {
					VOICE.start(v.get("host").getAsString(), v.get("port").getAsInt(), v.get("slot").getAsInt(),
						Base64.getDecoder().decode(v.get("key").getAsString()));
				}
			}
		}
	}

	private static String answerKey() {
		com.orbitclient.module.hud.PartyChatModule mod = com.orbitclient.module.ModuleManager.get(com.orbitclient.module.hud.PartyChatModule.class);
		return mod == null ? "Y" : mod.acceptKey.getKeyName();
	}

	private static String name(String name) {
		return name.isEmpty() ? "A friend" : name;
	}

	// ---------------------------------------------------------------- actions

	/** Calls a friend; while you're in a party this invites them to it. */
	public static void call(UUID friend, Consumer<String> done) {
		action("/party/call?to=" + friend, done);
	}

	public static void accept(Invite invite, Consumer<String> done) {
		action("/party/accept?party=" + invite.party(), done);
	}

	public static void decline(Invite invite, Consumer<String> done) {
		action("/party/decline?party=" + invite.party(), done);
	}

	public static void leave(Consumer<String> done) {
		action("/party/leave", done);
	}

	/** Looks GIFs up on Party Chat's server (only G-rated ones come back). Blocking: worker threads only. */
	public static JsonObject gifs(String ids) throws Exception {
		String server = CosmeticSync.server();
		if (server == null) throw new IllegalStateException("offline");
		return Friends.call(server, partyServer(), "/gifs/get?ids=" + ids, null);
	}

	/** Moves your side of the call from Orbit Launcher to this game. */
	public static void moveHere(Consumer<String> done) {
		action("/party/move?to=game", done);
	}

	/** The newest unanswered call, for the accept/decline keys and the HUD. */
	public static Invite latestInvite() {
		long now = System.currentTimeMillis();
		Invite latest = null;
		for (Invite i : invites) if (i.expiresAt() > now) latest = i;
		return latest;
	}

	private static void action(String path, Consumer<String> done) {
		Minecraft mc = Minecraft.getInstance();
		String server = CosmeticSync.server();
		if (!supported()) {
			done.accept("Party Chat is Windows-only in the beta");
			return;
		}
		if (server == null) {
			done.accept("Orbit's friends server isn't reachable right now");
			return;
		}
		UUID who = account;
		WORKER.execute(() -> {
			String error = null;
			JsonObject reply = null;
			try {
				reply = Friends.call(server, partyServer(), path + (path.contains("?") ? "&" : "?") + "device=game", null);
			} catch (Friends.ActionException e) {
				error = e.getMessage();
			} catch (Exception e) {
				error = "Can't reach Party Chat right now";
			}
			String result = error;
			JsonObject state = reply;
			mc.execute(() -> {
				if (who != null && !who.equals(account)) return;
				if (state != null) apply(state);
				nextPoll = 0;
				done.accept(result);
			});
		});
	}

	/** For tests only: shows this poll reply as if the server sent it, without connecting voice or polling. */
	public static void loadForTest(JsonObject reply) {
		nextPoll = Long.MAX_VALUE;
		testTalking = java.util.Set.of(2);
		JsonObject copy = new JsonObject();
		for (java.util.Map.Entry<String, JsonElement> e : reply.entrySet()) copy.add(e.getKey(), e.getValue());
		copy.add("voice", com.google.gson.JsonNull.INSTANCE);
		apply(copy);
	}
}
