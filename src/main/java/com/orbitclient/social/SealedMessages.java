package com.orbitclient.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * End-to-end encrypted friend messages, shared with Orbit Launcher (core/sealed.rs there explains the format; any
 * change here has to be made there too, and the tests of both check the same sample).
 *
 * <p>This account's key on this PC is the launcher's, in message-keys in its folder. The private half never leaves the
 * PC. Messages are locked for every PC of the friend and of the sender, so Orbit's server only passes them on.
 *
 * <p>Used on the friends worker thread only. Nothing from Minecraft in here, so it's tested on its own.
 */
final class SealedMessages {
	/** A request to the friends server as this account; null when the server doesn't have that route (yet). */
	interface Server {
		JsonObject call(String path) throws Exception;
	}

	/** Why a message wasn't sent, to show the player. */
	@SuppressWarnings("serial")
	static final class NotSent extends IOException {
		NotSent(String message) {
			super(message);
		}
	}

	static final String CANT_OPEN = "This message can't be opened on this PC.";
	private static final String MARK = "e2e1:";
	private static final int HEAD = 65, WRAP = 56, MAX_PCS = 16;
	private static final long REFRESH_MS = 5 * 60_000, SEND_ANYWAY_MS = 60_000;
	private static final HexFormat HEX = HexFormat.of();
	private static final SecureRandom RANDOM = new SecureRandom();
	/** What Java wants in front of a bare X25519 key. */
	private static final byte[] PRIVATE = HEX.parseHex("302e020100300506032b656e04220420"), PUBLIC = HEX.parseHex("302a300506032b656e032100");

	private final String me;
	private final PrivateKey secret;
	private final byte[] mine;
	private final String mineHex;
	private final Path seenFile;
	/** Every key each player has ever had here: who a message can be from, and what counts as new. */
	private final Map<String, Set<String>> seen = new TreeMap<>();
	/** The keys to lock new messages for. */
	private final Map<String, List<String>> on = new HashMap<>();
	private Set<String> asked = Set.of();
	private long checked;
	/** When the server was last told this PC's key. */
	private long told;
	/** The message id each salt came with: the same message sent again by the server isn't shown twice. */
	private final Map<String, Long> salts = new HashMap<>();
	private String heldTo, heldText;
	private long heldAt;
	private final Set<String> news = new TreeSet<>();

	SealedMessages(Path folder, UUID account) throws IOException, GeneralSecurityException {
		me = account.toString();
		Files.createDirectories(folder);
		byte[] key = loadSecret(folder.resolve(me + ".key"));
		secret = privateKey(key);
		mine = publicOf(secret);
		mineHex = HEX.formatHex(mine);
		seenFile = folder.resolve(me + ".game.json");
		try {
			if (Files.exists(seenFile)) {
				for (Map.Entry<String, JsonElement> e : JsonParser.parseString(Files.readString(seenFile)).getAsJsonObject().entrySet()) {
					Set<String> keys = new LinkedHashSet<>();
					for (JsonElement k : e.getValue().getAsJsonArray()) keys.add(k.getAsString());
					seen.put(e.getKey(), keys);
				}
			}
		} catch (RuntimeException e) {
			seen.clear(); // damaged: the keys are learned again
		}
	}

	boolean isFor(UUID account) {
		return me.equals(account.toString());
	}

	/** This account's key on this PC, made the first time. The launcher may be making it at the same moment. */
	private static byte[] loadSecret(Path file) throws IOException {
		for (int i = 0; i < 20; i++) {
			byte[] key = new byte[32];
			RANDOM.nextBytes(key);
			try {
				Files.writeString(file, HEX.formatHex(key), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
				try {
					Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
				} catch (UnsupportedOperationException ignored) {
					// Windows: the folder is only this user's already.
				}
				return key;
			} catch (FileAlreadyExistsException e) {
				String text = Files.readString(file).trim();
				if (text.matches("[0-9a-f]{64}")) return HEX.parseHex(text);
			}
			// Half written by the launcher: look again.
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		throw new IOException("the message key file is damaged");
	}

	// ---------------------------------------------------------------- friends' keys

	/** Tells the server this PC's key and asks for the keys of {@code who}. An older server has none. */
	private void refresh(Server server, Set<String> who) throws Exception {
		JsonObject all = new JsonObject();
		long now = System.currentTimeMillis();
		boolean known = now - told < REFRESH_MS;
		if (known || server.call("/keys/add?key=" + mineHex) != null) {
			if (!known) told = now;
			List<String> of = new ArrayList<>(who);
			for (int i = 0; i < of.size(); i += 100) {
				JsonObject part = server.call("/keys/list?of=" + String.join(",", of.subList(i, Math.min(of.size(), i + 100))));
				if (part == null || !part.has("keys")) continue;
				for (Map.Entry<String, JsonElement> e : part.getAsJsonObject("keys").entrySet()) all.add(e.getKey(), e.getValue());
			}
		}
		take(who, all);
	}

	void take(Set<String> who, JsonObject answer) {
		boolean changed = false;
		for (String uuid : who) {
			boolean known = hadKeys(uuid);
			List<String> use = new ArrayList<>();
			JsonArray list = answer.has(uuid) ? answer.getAsJsonArray(uuid) : new JsonArray();
			for (JsonElement e : list) {
				String key = e.getAsJsonObject().get("key").getAsString();
				if (!key.matches("[0-9a-f]{64}")) continue;
				if (e.getAsJsonObject().get("on").getAsBoolean()) use.add(key);
				if (seen.computeIfAbsent(uuid, k -> new LinkedHashSet<>()).add(key)) {
					changed = true;
					if (known && !key.equals(mineHex)) news.add(uuid);
				}
			}
			on.put(uuid, use);
		}
		if (!changed) return;
		JsonObject out = new JsonObject();
		seen.forEach((uuid, keys) -> {
			JsonArray a = new JsonArray();
			for (String k : keys) a.add(k);
			out.add(uuid, a);
		});
		try {
			Path next = seenFile.resolveSibling(seenFile.getFileName() + ".tmp");
			Files.writeString(next, out.toString());
			Files.move(next, seenFile, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			System.err.println("Orbit: couldn't save the known message keys: " + e);
		}
	}

	private boolean hadKeys(String uuid) {
		return !seen.getOrDefault(uuid, Set.of()).isEmpty();
	}

	private boolean encrypted(String uuid) {
		return !on.getOrDefault(uuid, List.of()).isEmpty();
	}

	// ---------------------------------------------------------------- polling and sending

	/**
	 * Opens the sealed messages in a poll. Each message gets "sealed" (whether it came encrypted), and the answer gets
	 * "encrypted" (friends whose chats are) and "newKeys" (players with a PC that wasn't there before).
	 */
	void openPoll(Server server, JsonObject poll) throws Exception {
		Set<String> who = new TreeSet<>();
		if (poll.has("friends")) for (JsonElement f : poll.getAsJsonArray("friends")) who.add(f.getAsJsonObject().get("uuid").getAsString());
		who.add(me);
		JsonArray messages = poll.has("messages") ? poll.getAsJsonArray("messages") : new JsonArray();
		boolean stranger = false;
		for (JsonElement e : messages) {
			JsonObject m = e.getAsJsonObject();
			String text = m.get("text").getAsString();
			stranger |= text.startsWith(MARK) && !senderKnown(m.get("from").getAsString(), decode(text));
		}
		long now = System.currentTimeMillis();
		if (stranger || now - checked > REFRESH_MS || !asked.equals(who)) {
			try {
				refresh(server, who);
				checked = now;
				asked = who;
			} catch (Exception e) {
				// Try the whole poll again: these would otherwise be shown as unreadable for good.
				if (stranger) throw e;
			}
		}
		for (JsonElement e : messages) {
			JsonObject m = e.getAsJsonObject();
			String text = m.get("text").getAsString();
			boolean sealed = text.startsWith(MARK);
			if (sealed) {
				String opened = read(m.get("id").getAsLong(), m.get("from").getAsString(), m.get("to").getAsString(), text);
				m.addProperty("text", opened == null ? CANT_OPEN : opened);
			}
			m.addProperty("sealed", sealed);
		}
		JsonArray encrypted = new JsonArray(), newKeys = new JsonArray();
		for (String uuid : who) if (encrypted(uuid)) encrypted.add(uuid);
		for (String uuid : news) newKeys.add(uuid);
		news.clear();
		poll.add("encrypted", encrypted);
		poll.add("newKeys", newKeys);
	}

	/** For a poll when there's no key to open anything with. */
	static void closePoll(JsonObject poll) {
		if (!poll.has("messages")) return;
		for (JsonElement e : poll.getAsJsonArray("messages")) {
			JsonObject m = e.getAsJsonObject();
			if (m.get("text").getAsString().startsWith(MARK)) m.addProperty("text", CANT_OPEN);
		}
	}

	/**
	 * What to send for {@code text}: sealed when the friend can read that. A friend who could before and can't now gets
	 * it unencrypted only when the player sends the same text again.
	 */
	String forFriend(Server server, UUID friend, String text) throws Exception {
		String to = friend.toString();
		refresh(server, new TreeSet<>(List.of(me, to)));
		if (encrypted(to)) {
			heldTo = null;
			Set<String> pcs = new LinkedHashSet<>(on.get(to));
			pcs.add(mineHex);
			pcs.addAll(on.getOrDefault(me, List.of()));
			List<byte[]> keys = new ArrayList<>();
			for (String k : pcs) if (keys.size() < MAX_PCS) keys.add(HEX.parseHex(k));
			byte[] messageKey = new byte[32], salt = new byte[32];
			RANDOM.nextBytes(messageKey);
			RANDOM.nextBytes(salt);
			return seal(secret, mine, me, to, text, keys, messageKey, salt);
		}
		if (!hadKeys(to)) return text;
		long now = System.currentTimeMillis();
		boolean again = to.equals(heldTo) && text.equals(heldText) && now - heldAt < SEND_ANYWAY_MS;
		heldTo = again ? null : to;
		heldText = text;
		heldAt = now;
		if (again) return text;
		throw new NotSent("Not sent: their Orbit can't read encrypted messages now. Send again to send it unencrypted");
	}

	private boolean senderKnown(String from, byte[] sealed) {
		if (sealed == null) return true; // not a real one: nothing to look up
		String sender = HEX.formatHex(sealed, 0, 32);
		return from.equals(me) && sender.equals(mineHex) || seen.getOrDefault(from, Set.of()).contains(sender);
	}

	/** The text of a sealed message, if it's really from {@code from} and for this PC; else null. */
	String read(long id, String from, String to, String text) {
		byte[] sealed = decode(text);
		if (sealed == null || !senderKnown(from, sealed)) return null;
		String opened = open(secret, mine, from, to, text);
		if (opened == null) return null;
		Long first = salts.putIfAbsent(HEX.formatHex(sealed, 32, 64), id);
		return first == null || first == id ? opened : null;
	}

	/** The code to compare with a friend; null when the chat isn't encrypted. */
	String safetyCode(UUID friend) throws GeneralSecurityException {
		String other = friend.toString();
		return encrypted(me) && encrypted(other) ? safetyCode(me, on.get(me), other, on.get(other)) : null;
	}

	// ---------------------------------------------------------------- the format

	static String seal(PrivateKey secret, byte[] sender, String from, String to, String text, List<byte[]> pcs, byte[] messageKey, byte[] salt)
		throws GeneralSecurityException {
		byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
		if (pcs.isEmpty() || pcs.size() > MAX_PCS || utf8.length > 0xFFFF) throw new GeneralSecurityException("can't be sealed");
		byte[] plain = new byte[(utf8.length + 2 + 63) / 64 * 64];
		plain[0] = (byte) (utf8.length >> 8);
		plain[1] = (byte) utf8.length;
		System.arraycopy(utf8, 0, plain, 2, utf8.length);
		byte[] place = place(from, to);
		byte[] body = aes(Cipher.ENCRYPT_MODE, messageKey, join(place, sender, salt), plain, 0, plain.length);
		byte[] about = join(place, sha256(body));
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.writeBytes(sender);
		out.writeBytes(salt);
		out.write(pcs.size());
		for (byte[] pc : pcs) {
			out.write(sha256(pc), 0, 8);
			out.writeBytes(aes(Cipher.ENCRYPT_MODE, wrapKey(agree(secret, pc), salt, sender, pc), about, messageKey, 0, 32));
		}
		out.writeBytes(body);
		return MARK + Base64.getEncoder().encodeToString(out.toByteArray());
	}

	static String open(PrivateKey secret, byte[] mine, String from, String to, String text) {
		byte[] in = decode(text);
		if (in == null) return null;
		int count = in[64] & 0xFF, bodyAt = HEAD + count * WRAP;
		if (count == 0 || count > MAX_PCS || in.length < bodyAt + 64 + 16) return null;
		try {
			byte[] sender = Arrays.copyOf(in, 32), salt = Arrays.copyOfRange(in, 32, 64), body = Arrays.copyOfRange(in, bodyAt, in.length);
			byte[] id = Arrays.copyOf(sha256(mine), 8), place = place(from, to);
			for (int at = HEAD; at < bodyAt; at += WRAP) {
				if (!Arrays.equals(in, at, at + 8, id, 0, 8)) continue;
				byte[] messageKey = aes(Cipher.DECRYPT_MODE, wrapKey(agree(secret, sender), salt, sender, mine), join(place, sha256(body)), in, at + 8, 48);
				byte[] plain = aes(Cipher.DECRYPT_MODE, messageKey, join(place, sender, salt), body, 0, body.length);
				int length = (plain[0] & 0xFF) << 8 | plain[1] & 0xFF;
				if (length + 2 > plain.length) return null;
				return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain, 2, length)).toString();
			}
		} catch (GeneralSecurityException | CharacterCodingException e) {
			// Not for this PC, or changed on the way.
		}
		return null;
	}

	/** 30 digits both friends see the same, made from the keys of all their PCs. */
	static String safetyCode(String a, List<String> aKeys, String b, List<String> bKeys) throws GeneralSecurityException {
		Map<String, List<String>> sides = new TreeMap<>(Map.of(a, aKeys, b, bKeys));
		StringBuilder text = new StringBuilder("orbit-e2e-v1 code");
		sides.forEach((uuid, list) -> {
			Set<String> keys = new TreeSet<>(list);
			text.append('|').append(uuid).append(':').append(keys.size());
			keys.forEach(text::append);
		});
		byte[] hash = sha256(text.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder code = new StringBuilder();
		for (int group = 0; group < 6; group++) {
			long n = 0;
			for (int i = 0; i < 5; i++) n = n << 8 | hash[group * 5 + i] & 0xFF;
			if (group > 0) code.append(' ');
			String digits = Long.toString(n % 100_000);
			code.append("0".repeat(5 - digits.length())).append(digits);
		}
		return code.toString();
	}

	/** The bytes of a sealed message, null when it isn't one. */
	private static byte[] decode(String text) {
		if (!text.startsWith(MARK)) return null;
		try {
			byte[] bytes = Base64.getDecoder().decode(text.substring(MARK.length()));
			return bytes.length < HEAD ? null : bytes;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static byte[] place(String from, String to) {
		return ("orbit-e2e-v1|" + from + "|" + to).getBytes(StandardCharsets.UTF_8);
	}

	/** HKDF-SHA256 with 32 bytes out (Java has its own only from 25). */
	private static byte[] wrapKey(byte[] shared, byte[] salt, byte[] sender, byte[] receiver) throws GeneralSecurityException {
		byte[] start = hmac(salt, shared);
		return hmac(start, join("orbit-e2e-v1 key".getBytes(StandardCharsets.UTF_8), sender, receiver, new byte[]{1}));
	}

	private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key, "HmacSHA256"));
		return mac.doFinal(data);
	}

	/** Every key is used once, so the nonce is zero. */
	private static byte[] aes(int mode, byte[] key, byte[] about, byte[] in, int at, int length) throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, new byte[12]));
		cipher.updateAAD(about);
		return cipher.doFinal(in, at, length);
	}

	static PrivateKey privateKey(byte[] key) throws GeneralSecurityException {
		return KeyFactory.getInstance("X25519").generatePrivate(new PKCS8EncodedKeySpec(join(PRIVATE, key)));
	}

	/** The public half: the key applied to X25519's base point, 9. */
	static byte[] publicOf(PrivateKey secret) throws GeneralSecurityException {
		byte[] base = new byte[32];
		base[0] = 9;
		return agree(secret, base);
	}

	/** Java refuses a key made to give a known (all zero) result by itself. */
	private static byte[] agree(PrivateKey secret, byte[] key) throws GeneralSecurityException {
		KeyAgreement agreement = KeyAgreement.getInstance("X25519");
		agreement.init(secret);
		agreement.doPhase(KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(join(PUBLIC, key))), true);
		return agreement.generateSecret();
	}

	private static byte[] sha256(byte[] data) throws GeneralSecurityException {
		return MessageDigest.getInstance("SHA-256").digest(data);
	}

	private static byte[] join(byte[]... parts) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] part : parts) out.writeBytes(part);
		return out.toByteArray();
	}
}
