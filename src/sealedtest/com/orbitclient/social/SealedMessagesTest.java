package com.orbitclient.social;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Plain Java (SealedMessages needs only Gson):
 * without arguments it checks the format, with the same sample as Orbit Launcher's core/sealed.rs; with
 * "server token uuid folder do.." it talks to a test copy of the friends server (test_e2e.py).
 */
public final class SealedMessagesTest {
	private static final String A = "00000000-0000-4000-8000-00000000000a", B = "00000000-0000-4000-8000-00000000000b";
	private static final String SAMPLE_SHA256 = "9efa4fc2be36aaf77779712b9fb41180da97b00c7ca92254bcfa18afcc4fe165", SAMPLE_CODE = "11730 08988 42252 32435 73303 79742";

	public static void main(String[] args) throws Exception {
		if (args.length > 0) talk(args);
		else format();
	}

	private static PrivateKey secret(int n) throws Exception {
		byte[] key = new byte[32];
		Arrays.fill(key, (byte) n);
		return SealedMessages.privateKey(key);
	}

	private static byte[] pub(int n) throws Exception {
		return SealedMessages.publicOf(secret(n));
	}

	private static String hex(byte[] b) {
		return HexFormat.of().formatHex(b);
	}

	private static void check(String what, boolean ok) {
		if (!ok) throw new AssertionError(what);
		System.out.println("ok   " + what);
	}

	private static byte[] filled(int n) {
		byte[] b = new byte[32];
		Arrays.fill(b, (byte) n);
		return b;
	}

	private static void format() throws Exception {
		String text = "Hallo 🙂 [gif:abc]";
		String sample = SealedMessages.seal(secret(1), pub(1), A, B, text, List.of(pub(2), pub(3), pub(1)), filled(7), filled(9));
		String sha = hex(MessageDigest.getInstance("SHA-256").digest(sample.getBytes()));
		String code = SealedMessages.safetyCode(B, List.of(hex(pub(2)), hex(pub(3))), A, List.of(hex(pub(1))));
		System.out.println("sample " + sha + " / " + code);
		check("sample matches the launcher's", sha.equals(SAMPLE_SHA256) && code.equals(SAMPLE_CODE));
		for (int n = 1; n <= 3; n++) check("PC " + n + " opens it", text.equals(SealedMessages.open(secret(n), pub(n), A, B, sample)));
		check("another PC doesn't", SealedMessages.open(secret(4), pub(4), A, B, sample) == null);
		check("not the other way round", SealedMessages.open(secret(2), pub(2), B, A, sample) == null);
		byte[] bytes = Base64.getDecoder().decode(sample.substring(5));
		boolean noticed = true, cut = true;
		for (int i = 0; i < bytes.length; i++) {
			byte[] changed = bytes.clone();
			changed[i] ^= 1;
			boolean opened = SealedMessages.open(secret(2), pub(2), A, B, "e2e1:" + Base64.getEncoder().encodeToString(changed)) != null;
			noticed &= opened == (i >= 65 + 56 && i < 65 + 3 * 56); // the other PCs' parts
			cut &= SealedMessages.open(secret(2), pub(2), A, B, "e2e1:" + Base64.getEncoder().encodeToString(Arrays.copyOf(bytes, i))) == null;
		}
		check("every changed byte is noticed", noticed);
		check("every cut-off message is refused", cut);
		boolean refused = false;
		try {
			SealedMessages.seal(secret(1), pub(1), A, B, "x", List.of(new byte[32]), filled(7), filled(9));
		} catch (java.security.GeneralSecurityException e) {
			refused = true;
		}
		check("a key with a known result is refused", refused);

		Path folder = Files.createTempDirectory("orbit-sealed");
		SealedMessages b = new SealedMessages(folder, UUID.fromString(B));
		byte[] mine = pubOfFile(folder.resolve(B + ".key"));
		String from1 = SealedMessages.seal(secret(1), pub(1), A, B, "hi", List.of(mine), filled(3), filled(4));
		check("not one of A's keys yet", b.read(1, A, B, from1) == null);
		b.take(Set.of(A), keys(1));
		check("now it is", "hi".equals(b.read(1, A, B, from1)) && "hi".equals(b.read(1, A, B, from1)));
		check("the same message under another number isn't shown", b.read(2, A, B, from1) == null);
		String from5 = SealedMessages.seal(secret(5), pub(5), A, B, "I'm A", List.of(mine), filled(5), filled(6));
		check("someone else saying they're A", b.read(3, A, B, from5) == null);
		try (var files = Files.walk(folder)) {
			for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
		}
		System.out.println("ALL PASSED");
	}

	private static byte[] pubOfFile(Path file) throws Exception {
		return SealedMessages.publicOf(SealedMessages.privateKey(HexFormat.of().parseHex(Files.readString(file))));
	}

	private static JsonObject keys(int n) throws Exception {
		return JsonParser.parseString("{\"" + A + "\":[{\"key\":\"" + hex(pub(n)) + "\",\"on\":true}]}").getAsJsonObject();
	}

	private static JsonObject post(String url, String token, String body) throws Exception {
		HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
			.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body)).build(), HttpResponse.BodyHandlers.ofString());
		return r.statusCode() == 404 ? null : JsonParser.parseString(r.body()).getAsJsonObject();
	}

	private static void talk(String[] a) throws Exception {
		SealedMessages sealed = new SealedMessages(Path.of(a[3], "message-keys"), UUID.fromString(a[2]));
		SealedMessages.Server server = path -> post(a[0] + path, a[1], null);
		String out;
		if (a[4].equals("send")) {
			try {
				out = post(a[0] + "/messages/send?to=" + a[5], a[1], sealed.forFriend(server, UUID.fromString(a[5]), JsonParser.parseString(a[6]).getAsString())).toString();
			} catch (SealedMessages.NotSent e) {
				JsonObject error = new JsonObject();
				error.addProperty("error", e.getMessage());
				out = error.toString();
			}
		} else {
			JsonObject poll = post(a[0] + "/social/poll?since=0&presence=0&e2e=1", a[1], null);
			sealed.openPoll(server, poll);
			out = a[4].equals("code") ? "\"" + sealed.safetyCode(UUID.fromString(a[5])) + "\"" : poll.toString();
		}
		System.out.write((">>" + out + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		System.out.flush();
	}
}
