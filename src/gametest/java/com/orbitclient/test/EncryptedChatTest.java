package com.orbitclient.test;

import com.orbitclient.account.SessionSwitcher;
import com.orbitclient.gui.FriendsScreen;
import com.orbitclient.social.Friends;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * `gradlew runClientGameTest -PchatTest=http://127.0.0.1:port,token`: the Friends screen's chat against a local test
 * server, as a made-up player. orbit-cosmetics-patch/locks/test/test_game.py starts it, with a test server and a friend
 * who uses the launcher's code (B) and one with an Orbit from before encryption (C), and its own APPDATA folder.
 */
@SuppressWarnings("UnstableApiUsage")
public class EncryptedChatTest implements FabricClientGameTest {
	private static final UUID A = UUID.fromString("00000000-0000-4000-8000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-4000-8000-00000000000b");
	private static final UUID C = UUID.fromString("00000000-0000-4000-8000-00000000000c");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!Boolean.getBoolean("orbit.chatTest")) return;
		// Never with the player's own keys and accounts.
		if (System.getenv("ORBIT_CHAT_TEST_DIR") == null || !System.getenv("ORBIT_CHAT_TEST_DIR").equals(System.getenv("APPDATA")))
			throw new AssertionError("Run this through test_game.py: it needs its own APPDATA folder");
		CompletableFuture<Void> switched = context.computeOnClient(mc -> SessionSwitcher.switchTo("TestPlayer", A, "not-a-real-token"));
		until(context, "the test account", switched::isDone);
		context.getInput().resizeWindow(1600, 900);
		context.waitTicks(20);

		context.setScreen(() -> new FriendsScreen(B));
		until(context, "the chat with B being encrypted", () -> Friends.encrypted(B));
		send(context, "hello from the game");
		until(context, "B's answer", () -> has(B, "hello from the launcher", true));
		check("the game's own message opens and is marked encrypted", has(B, "hello from the game", true));
		shot(context, "chat-01-encrypted");

		// The safety code, by clicking the line that says it's encrypted.
		String[] code = {null};
		context.runOnClient(mc -> Friends.safetyCode(B, c -> code[0] = c));
		until(context, "the safety code", () -> code[0] != null);
		System.out.println("[CHAT] code " + code[0]);
		double[] at = context.computeOnClient(mc -> {
			double scale = mc.getWindow().getGuiScale();
			int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
			int pw = Math.min(600, w - 20), ph = Math.min(360, h - 20), left = Math.min(230, Math.round(pw * 0.42f));
			return new double[] {((w - pw) / 2 + left + 60) * scale, ((h - ph) / 2 + 48) * scale};
		});
		context.getInput().setCursorPos(at[0], at[1]);
		context.waitTicks(2);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		shot(context, "chat-02-safety-code");

		// Someone whose Orbit can't read encrypted messages.
		context.setScreen(() -> new FriendsScreen(C));
		until(context, "C's plain message", () -> has(C, "hi from an old version", false));
		check("the chat with C isn't encrypted", !Friends.encrypted(C));
		send(context, "plain from the game");
		until(context, "the plain message", () -> has(C, "plain from the game", false));
		shot(context, "chat-03-not-encrypted");
		context.setScreen(() -> null);

		// While playing.
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			sp.getClientWorld().waitForChunksRender();
			context.setScreen(() -> new FriendsScreen(B));
			context.waitTicks(10);
			send(context, "from inside a world");
			until(context, "the message sent from a world", () -> has(B, "from inside a world", true));
			until(context, "B's second answer", () -> has(B, "seen in your world", true));
			shot(context, "chat-04-in-a-world");
			context.setScreen(() -> null);
		}
		System.out.println("[CHAT] done");
	}

	private static void send(ClientGameTestContext context, String text) {
		context.runOnClient(mc -> {
			// The message box: the lower of the screen's two.
			net.minecraft.client.gui.components.EditBox box = null;
			for (var child : mc.screen.children())
				if (child instanceof net.minecraft.client.gui.components.EditBox b && (box == null || b.getY() > box.getY())) box = b;
			mc.screen.setFocused(box);
		});
		context.getInput().typeChars(text);
		context.waitTicks(2);
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
	}

	private static boolean has(UUID friend, String text, boolean sealed) {
		List<Friends.Message> chat = Friends.chat(friend);
		return chat.stream().anyMatch(m -> m.text().equals(text) && m.sealed() == sealed);
	}

	private static void until(ClientGameTestContext context, String what, BooleanSupplier done) {
		long end = System.currentTimeMillis() + 45_000;
		while (!context.computeOnClient(mc -> done.getAsBoolean())) {
			if (System.currentTimeMillis() > end) throw new AssertionError("Waited 45 seconds for " + what + "; status: " + Friends.status());
			context.waitTick();
		}
		System.out.println("[CHAT] ok " + what);
	}

	private static void check(String what, boolean ok) {
		if (!ok) throw new AssertionError("Not true: " + what);
		System.out.println("[CHAT] ok " + what);
	}

	private static void shot(ClientGameTestContext context, String name) {
		context.waitTicks(10);
		context.takeScreenshot(name);
	}
}
