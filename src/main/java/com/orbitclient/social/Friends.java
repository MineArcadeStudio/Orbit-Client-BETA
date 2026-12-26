package com.orbitclient.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orbitclient.config.ClientSettings;
import com.orbitclient.cosmetics.CosmeticSync;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Friends through the cosmetics server (server/CosmeticsServer.java): your friends and whether they're
 * online (and on which server), friend requests, blocks and direct messages. Polls every few seconds,
 * on menus and in-game; the poll is also the heartbeat that shows you online to your friends.
 * State is read and changed on the game thread only; the network runs on a worker.
 */
public final class Friends {
	public record Person(UUID uuid, String name) {
	}

	public record Friend(UUID uuid, String name, boolean online, String server) {
		/**
		 * "Online", "Playing on X" (a well-known public server), "Playing on a server" (any other: its address
		 * isn't shown), "In singleplayer", "In Orbit Launcher" or "Offline".
		 */
		public String status() {
			if (!online) return "Offline";
			return switch (server) {
				case "" -> "Online";
				case "singleplayer" -> "In singleplayer";
				case "launcher" -> "In Orbit Launcher";
				default -> {
					String shown = PublicServers.shown(server);
					yield shown != null ? "Playing on " + shown : "Playing on a server";
				}
			};
		}

		/** On a server of any kind (not singleplayer, menus or the launcher). */
		public boolean onServer() {
			return online && !server.isEmpty() && !server.equals("singleplayer") && !server.equals("launcher");
		}

		/** On a well-known public server: friends can join it straight away. */
		public boolean joinable() {
			return onServer() && PublicServers.shown(server) != null;
		}

		/** On another server: friends ask to join (JoinRequests) instead. */
		public boolean askable() {
			return onServer() && !joinable();
		}
	}

	/** {@code sealed}: it came end-to-end encrypted. */
	public record Message(long id, UUID from, UUID to, String text, long time, boolean sealed) {
	}

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "Orbit friends");
		t.setDaemon(true);
		return t;
	});
	private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(5000L);
	private static final long POLL_MS = 6000, FAST_POLL_MS = 2000, RETRY_MS = 15000;
	private static final int CHAT_HISTORY = 200;

	private static List<Friend> friends = List.of();
	private static List<Person> incoming = List.of(), outgoing = List.of(), blocked = List.of();
	private static volatile Set<UUID> friendIds = Set.of();
	private static final Map<UUID, List<Message>> CHATS = new HashMap<>();
	private static final Map<UUID, Integer> UNREAD = new HashMap<>();
	/** Friends whose messages are end-to-end encrypted. */
	private static Set<UUID> encrypted = Set.of();
	/** This account's message keys; the worker's only. */
	private static SealedMessages sealed;
	private static long lastMessage;
	private static boolean loaded;
	private static String status = "Connecting...";
	private static UUID account;
	private static long nextPoll;
	private static volatile boolean polling;
	/** The conversation on screen: it polls faster and its messages aren't unread. */
	public static UUID openChat;
	/** While the friends screen is open, polls are faster. */
	public static boolean screenOpen;

	private Friends() {
	}

	// ---------------------------------------------------------------- reading (game thread)

	public static List<Friend> friends() {
		return friends;
	}

	public static List<Person> incoming() {
		return incoming;
	}

	public static List<Person> outgoing() {
		return outgoing;
	}

	public static List<Person> blocked() {
		return blocked;
	}

	public static List<Message> chat(UUID friend) {
		return CHATS.getOrDefault(friend, List.of());
	}

	/** Whether messages with this friend are end-to-end encrypted (their Orbit can read those). */
	public static boolean encrypted(UUID friend) {
		return encrypted.contains(friend);
	}

	public static int unread(UUID friend) {
		return UNREAD.getOrDefault(friend, 0);
	}

	public static int totalUnread() {
		return UNREAD.values().stream().mapToInt(Integer::intValue).sum();
	}

	public static void markRead(UUID friend) {
		UNREAD.remove(friend);
	}

	public static long onlineCount() {
		return friends.stream().filter(Friend::online).count();
	}

	/** Badges, nametags: safe from any thread. */
	public static boolean isFriend(UUID uuid) {
		return friendIds.contains(uuid);
	}

	public static boolean loaded() {
		return loaded;
	}

	/** Empty when all is well, else why the list may be out of date. */
	public static String status() {
		return status;
	}

	public static UUID me() {
		return Minecraft.getInstance().getUser().getProfileId();
	}

	// ---------------------------------------------------------------- polling

	public static void tick() {
		Minecraft mc = Minecraft.getInstance();
		UUID me = me();
		if (!me.equals(account)) {
			// Another account (switched in-game): its friends, not the last one's.
			account = me;
			friends = List.of();
			incoming = outgoing = blocked = List.of();
			friendIds = Set.of();
			CHATS.clear();
			UNREAD.clear();
			encrypted = Set.of();
			lastMessage = 0;
			loaded = false;
			status = "Connecting...";
			nextPoll = 0;
		}
		long now = System.currentTimeMillis();
		if (polling || now < nextPoll) return;
		String server = CosmeticSync.server();
		if (server == null) {
			nextPoll = now + 2000;
			return;
		}
		nextPoll = now + (screenOpen || openChat != null ? FAST_POLL_MS : POLL_MS);
		StringBuilder path = new StringBuilder("/social/poll?since=").append(lastMessage).append("&e2e=1&server=").append(enc(presence(mc)));
		if (!ClientSettings.INSTANCE.friendsOnline.isOn()) path.append("&presence=0");
		polling = true;
		WORKER.execute(() -> {
			try {
				JsonObject result = call(server, server, path.toString(), null, me);
				SealedMessages keys = null;
				try {
					keys = sealed(me);
				} catch (Exception e) {
					// Friends and plain messages still work without the key.
					SealedMessages.closePoll(result);
				}
				if (keys != null) keys.openPoll(keyServer(server, me), result);
				mc.execute(() -> apply(me, result));
			} catch (Exception e) {
				String why = e instanceof ActionException ? e.getMessage() : "Can't reach Orbit's friends server";
				mc.execute(() -> {
					status = why;
					nextPoll = System.currentTimeMillis() + RETRY_MS;
				});
			} finally {
				polling = false;
			}
		});
	}

	/** What friends see you doing: a server address, singleplayer, or nothing (menus, or hidden). */
	private static String presence(Minecraft mc) {
		if (!ClientSettings.INSTANCE.shareServer.isOn() || !ClientSettings.INSTANCE.friendsOnline.isOn()) return "";
		if (mc.getSingleplayerServer() != null) return "singleplayer";
		ServerData data = mc.getCurrentServer();
		if (data == null || data.isRealm() || mc.level == null) return "";
		// Only a well-known public server's address goes to friends; any other is just "a server" (they ask to join).
		String ip = data.ip.trim();
		return PublicServers.shown(ip) != null && ip.matches("[A-Za-z0-9._:\\-]{1,100}") ? ip : "server";
	}

	private static void apply(UUID me, JsonObject r) {
		if (!me.equals(account)) return; // switched accounts while this was on its way
		Minecraft mc = Minecraft.getInstance();
		boolean notify = loaded && ClientSettings.INSTANCE.friendNotifications.isOn();

		List<Friend> newFriends = new ArrayList<>();
		for (JsonElement e : array(r, "friends")) {
			JsonObject o = e.getAsJsonObject();
			UUID u = uuid(o);
			if (u != null) newFriends.add(new Friend(u, str(o, "name"), o.has("online") && o.get("online").getAsBoolean(), str(o, "server")));
		}
		newFriends.sort((a, b) -> a.online() != b.online() ? (a.online() ? -1 : 1) : a.name().compareToIgnoreCase(b.name()));
		List<Person> newIncoming = people(r, "incoming"), newOutgoing = people(r, "outgoing"), newBlocked = people(r, "blocked");

		if (notify) {
			Map<UUID, Friend> before = new HashMap<>();
			for (Friend f : friends) before.put(f.uuid(), f);
			Set<UUID> askedBefore = new HashSet<>();
			for (Person p : outgoing) askedBefore.add(p.uuid());
			for (Friend f : newFriends) {
				Friend old = before.get(f.uuid());
				if (old == null && askedBefore.contains(f.uuid())) toast(f.name() + " accepted your friend request", "You're friends now");
				else if (old != null && !old.online() && f.online()) toast(f.name() + " is online", f.status());
			}
			Set<UUID> requestsBefore = new HashSet<>();
			for (Person p : incoming) requestsBefore.add(p.uuid());
			for (Person p : newIncoming) {
				if (!requestsBefore.contains(p.uuid())) toast("Friend request from " + p.name(), "Open Friends in the Orbit menu to accept");
			}
		}

		Map<UUID, String> names = new HashMap<>();
		for (Friend f : newFriends) names.put(f.uuid(), f.name());
		Set<UUID> newEncrypted = new HashSet<>();
		for (JsonElement e : array(r, "encrypted")) newEncrypted.add(parse(e.getAsString()));
		encrypted = newEncrypted;
		// Shown even with notifications off: it's how a player would notice a key that isn't their friend's.
		for (JsonElement e : array(r, "newKeys")) {
			UUID u = parse(e.getAsString());
			if (me.equals(u)) toast("Your account is on a new PC", "Not you? Change your Microsoft password");
			else if (names.containsKey(u)) toast(names.get(u) + " has a new PC", "Your safety code with them changed");
		}
		for (JsonElement e : array(r, "messages")) {
			JsonObject o = e.getAsJsonObject();
			long id = o.get("id").getAsLong();
			UUID from = parse(str(o, "from")), to = parse(str(o, "to"));
			if (from == null || to == null || id <= lastMessage) continue;
			lastMessage = id;
			UUID other = from.equals(me) ? to : from;
			List<Message> chat = CHATS.computeIfAbsent(other, k -> new ArrayList<>());
			chat.add(new Message(id, from, to, str(o, "text"), o.get("time").getAsLong(),
				o.has("sealed") && o.get("sealed").getAsBoolean()));
			if (chat.size() > CHAT_HISTORY) chat.removeFirst();
			if (!from.equals(me) && loaded && !other.equals(openChat)) {
				UNREAD.merge(other, 1, Integer::sum);
				String text = str(o, "text"), join = JoinRequests.describe(text, false);
				if (JoinRequests.isAsk(text)) {
					// Shown even with chat notifications off: they're waiting for an answer.
					if (loaded) toast(names.getOrDefault(other, "A friend") + " wants to join you", "Open Friends in the Orbit menu to let them in");
				} else if (notify) {
					toast(names.getOrDefault(other, "A friend"), join != null ? join : text.replaceAll("\\[gif:[A-Za-z0-9]{1,40}\\]", "GIF").trim());
				}
			}
		}

		friends = List.copyOf(newFriends);
		incoming = newIncoming;
		outgoing = newOutgoing;
		blocked = newBlocked;
		Set<UUID> ids = new HashSet<>();
		for (Friend f : newFriends) ids.add(f.uuid());
		friendIds = Set.copyOf(ids);
		// Chats of people who aren't friends anymore (unfriended, blocked) are dropped.
		CHATS.keySet().retainAll(ids);
		UNREAD.keySet().retainAll(ids);
		loaded = true;
		status = "";
	}

	/** For tests only: shows this poll result as if the server sent it, and stops polling. */
	public static void loadForTest(JsonObject poll) {
		account = me();
		nextPoll = Long.MAX_VALUE;
		apply(account, poll);
	}

	static void toast(String title, String text) {
		Minecraft mc = Minecraft.getInstance();
		SystemToast.add(mc.getToastManager(), TOAST, Component.literal(title), Component.literal(text.length() > 80 ? text.substring(0, 79) + "…" : text));
	}

	// ---------------------------------------------------------------- actions

	/** Sends a friend request by Minecraft name; done gets null when sent, else why not. */
	public static void add(String name, Consumer<String> done) {
		action("/friends/request?name=" + enc(name.trim()), null, done);
	}

	public static void accept(UUID uuid, Consumer<String> done) {
		action("/friends/accept?uuid=" + uuid, null, done);
	}

	/** Unfriend, decline a request or cancel yours. */
	public static void remove(UUID uuid, Consumer<String> done) {
		action("/friends/remove?uuid=" + uuid, null, done);
	}

	public static void block(UUID uuid, Consumer<String> done) {
		action("/block?uuid=" + uuid, null, done);
	}

	public static void unblock(UUID uuid, Consumer<String> done) {
		action("/unblock?uuid=" + uuid, null, done);
	}

	public static void message(UUID to, String text, Consumer<String> done) {
		run(done, (server, me) -> {
			String body;
			try {
				body = sealed(me).forFriend(keyServer(server, me), to, text);
			} catch (SealedMessages.NotSent e) {
				throw new ActionException(e.getMessage());
			} catch (java.security.GeneralSecurityException | java.nio.file.FileSystemException e) {
				throw new ActionException("Not sent: can't use this PC's message key");
			}
			call(server, server, "/messages/send?to=" + to, body, me);
		});
	}

	/** The code to compare with a friend, to be sure nobody else reads the chat; null when it isn't encrypted. */
	public static void safetyCode(UUID friend, Consumer<String> done) {
		UUID me = me();
		WORKER.execute(() -> {
			String code;
			try {
				code = sealed(me).safetyCode(friend);
			} catch (Exception e) {
				code = null;
			}
			String result = code;
			Minecraft.getInstance().execute(() -> done.accept(result));
		});
	}

	/** This account's keys, in the launcher's folder: the launcher and the game share them. */
	private static SealedMessages sealed(UUID me) throws Exception {
		if (sealed == null || !sealed.isFor(me)) sealed = new SealedMessages(launcherFolder().resolve("message-keys"), me);
		return sealed;
	}

	private static Path launcherFolder() {
		String home = System.getProperty("user.home"), os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
		String appData = System.getenv("APPDATA"), xdg = System.getenv("XDG_DATA_HOME");
		if (os.contains("win") && appData != null && !appData.isBlank()) return Path.of(appData, ".orbitlauncher");
		if (os.contains("mac")) return Path.of(home, "Library", "Application Support", ".orbitlauncher");
		return (xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(home, ".local", "share")).resolve(".orbitlauncher");
	}

	private static SealedMessages.Server keyServer(String server, UUID me) {
		return path -> {
			try {
				return call(server, server, path, null, me);
			} catch (ActionException e) {
				if (NEEDS_UPDATE.equals(e.getMessage())) return null;
				throw e;
			}
		};
	}

	private interface Task {
		void run(String server, UUID me) throws Exception;
	}

	private static void action(String path, String body, Consumer<String> done) {
		run(done, (server, me) -> call(server, server, path, body, me));
	}

	private static void run(Consumer<String> done, Task task) {
		Minecraft mc = Minecraft.getInstance();
		String server = CosmeticSync.server();
		if (server == null) {
			done.accept("Orbit's friends server isn't reachable right now");
			return;
		}
		UUID me = me();
		WORKER.execute(() -> {
			String error = null;
			try {
				task.run(server, me);
			} catch (ActionException e) {
				error = e.getMessage();
			} catch (Exception e) {
				error = "Can't reach Orbit's friends server";
			}
			String result = error;
			mc.execute(() -> {
				if (!me.equals(account)) return;
				nextPoll = 0; // show the change right away
				done.accept(result);
			});
		});
	}

	// ---------------------------------------------------------------- HTTP

	private static final String NEEDS_UPDATE = "Orbit's friends server needs an update";

	/** A refusal from the server, with its message (e.g. "No Minecraft player is called X"). */
	static final class ActionException extends IOException {
		ActionException(String message) {
			super(message);
		}
	}

	static JsonObject call(String server, String path, String body) throws Exception {
		return call(server, server, path, body);
	}

	/**
	 * A request to {@code target} signed in with the token for {@code server}, the cosmetics server. Party Chat's
	 * own server takes the same sign-in and checks it with the cosmetics server.
	 */
	static JsonObject call(String server, String target, String path, String body) throws Exception {
		return call(server, target, path, body, null);
	}

	/** {@code as}: the account this was asked for, when it matters (null: whoever is signed in). */
	private static JsonObject call(String server, String target, String path, String body, UUID as) throws Exception {
		for (int attempt = 0; attempt < 2; attempt++) {
			CosmeticSync.Session session = CosmeticSync.session(server);
			if (session != null && as != null && !as.equals(session.user())) throw new ActionException("You switched accounts, so this wasn't sent");
			String token = session == null ? null : session.token();
			if (token == null) throw new ActionException("Couldn't sign in to Orbit's friends server (offline account?)");
			HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(target + path)).timeout(Duration.ofSeconds(10))
				.header("Authorization", "Bearer " + token).header("Content-Type", "text/plain; charset=utf-8")
				.POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build(), CosmeticSync.limited());
			if (r.statusCode() == 401 && attempt == 0) {
				CosmeticSync.invalidate(token);
				continue;
			}
			JsonObject json;
			try {
				json = JsonParser.parseString(r.body()).getAsJsonObject();
			} catch (Exception e) {
				// An old cosmetics server without these routes answers with a 404 page.
				throw new ActionException(r.statusCode() == 404 ? NEEDS_UPDATE : "Friends server error (" + r.statusCode() + ")");
			}
			if (r.statusCode() >= 400) throw new ActionException(json.has("error") ? json.get("error").getAsString() : "Friends server error (" + r.statusCode() + ")");
			return json;
		}
		throw new ActionException("Couldn't sign in to Orbit's friends server");
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	private static JsonArray array(JsonObject o, String key) {
		return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
	}

	private static List<Person> people(JsonObject r, String key) {
		List<Person> list = new ArrayList<>();
		for (JsonElement e : array(r, key)) {
			UUID u = uuid(e.getAsJsonObject());
			if (u != null) list.add(new Person(u, str(e.getAsJsonObject(), "name")));
		}
		list.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
		return List.copyOf(list);
	}

	private static UUID uuid(JsonObject o) {
		return parse(str(o, "uuid"));
	}

	private static UUID parse(String s) {
		try {
			return UUID.fromString(s);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static String str(JsonObject o, String key) {
		return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
	}
}
