package com.orbitclient.test;

import com.google.gson.JsonParser;
import com.orbitclient.gui.FriendsScreen;
import com.orbitclient.module.ModuleManager;
import com.orbitclient.module.hud.PartyChatModule;
import com.orbitclient.social.Friends;
import com.orbitclient.social.PartyChat;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.util.UUID;

/**
 * `gradlew runClientGameTest -PpartyShots`: screenshots of Party Chat (the Friends screen's PARTY tab, the CALL
 * button and the in-game overlay) with controlled test data as the server would send it. No voice connects and
 * nothing reaches a real server.
 */
@SuppressWarnings("UnstableApiUsage")
public class PartyChatScreenshotTest implements FabricClientGameTest {
	private static final UUID JEB = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
	private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
	private static final UUID DINNERBONE = UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6");
	private static final UUID GRUMM = UUID.fromString("0d7df8b4-5d6a-4c23-8a9c-ff9e1b6b4b8f");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!Boolean.getBoolean("orbit.partyShots")) return;
		// Noise suppression: RNNoise's weights load from the mod jar, and it turns fan-like noise (pink noise and mains
		// hum) well down. About 22 dB here; flat white hiss is RNNoise's weakest case, so it isn't the test.
		context.runOnClient(mc -> {
			com.orbitclient.voice.RnNoise rn = new com.orbitclient.voice.RnNoise();
			java.util.Random random = new java.util.Random(3);
			float[] in = new float[480], out = new float[480];
			double before = 0, after = 0, b0 = 0, b1 = 0, b2 = 0;
			int t = 0;
			for (int frame = 0; frame < 200; frame++) {
				for (int i = 0; i < 480; i++, t++) {
					double w = random.nextGaussian();
					b0 = 0.99765 * b0 + w * 0.0990460;
					b1 = 0.96300 * b1 + w * 0.2965164;
					b2 = 0.57000 * b2 + w * 1.0526913;
					in[i] = (float) ((b0 + b1 + b2 + w * 0.1848) * 300 + 400 * Math.sin(2 * Math.PI * 120 * t / 48000.0));
				}
				rn.processFrame(out, 0, in, 0, 0f);
				if (frame < 100) continue;
				for (int i = 0; i < 480; i++) {
					before += in[i] * in[i];
					after += out[i] * out[i];
				}
			}
			double drop = 10 * Math.log10(before / after);
			com.orbitclient.OrbitClient.LOGGER.info("RNNoise check: fan-like noise {} dB quieter", String.format("%.1f", drop));
			if (!(drop > 15)) throw new AssertionError("RNNoise only took " + drop + " dB off fan-like noise");
		});
		context.getInput().resizeWindow(1600, 900);
		context.waitTicks(30);
		context.runOnClient(mc -> {
			Friends.loadForTest(JsonParser.parseString("""
				{"friends":[
				  {"uuid":"%s","name":"jeb_","online":true,"server":"farms.minearcade.org"},
				  {"uuid":"%s","name":"Notch","online":true,"server":"play.hypixel.net"},
				  {"uuid":"%s","name":"Dinnerbone","online":true,"server":"launcher"},
				  {"uuid":"%s","name":"Grumm","online":false,"server":""}],
				 "incoming":[], "outgoing":[], "blocked":[], "messages":[], "lastMessage":0}
				""".formatted(JEB, NOTCH, DINNERBONE, GRUMM)).getAsJsonObject());
			PartyChat.loadForTest(state(mc, false, false));
		});
		// Not in a call yet.
		context.setScreen(FriendsScreen::new);
		context.runOnClient(mc -> openPartyTab(mc));
		context.waitTicks(10);
		context.takeScreenshot("party-01-not-in-call");

		// jeb_ is calling.
		context.runOnClient(mc -> PartyChat.loadForTest(state(mc, false, true)));
		context.waitTicks(10);
		context.takeScreenshot("party-02-incoming");

		// In a group call: you, jeb_ (talking), Notch, and Dinnerbone ringing.
		context.runOnClient(mc -> PartyChat.loadForTest(state(mc, true, false)));
		context.waitTicks(10);
		context.takeScreenshot("party-03-in-call");

		// The chat header's call button.
		context.setScreen(() -> new FriendsScreen(GRUMM));
		context.waitTicks(10);
		context.takeScreenshot("party-04-chat-offline-friend");
		context.setScreen(() -> new FriendsScreen(DINNERBONE));
		context.waitTicks(10);
		context.takeScreenshot("party-05-chat-ringing");
		context.setScreen(() -> null);

		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			sp.getClientWorld().waitForChunksRender();
			context.runOnClient(mc -> ModuleManager.get(PartyChatModule.class).setEnabled(true));
			context.waitTicks(10);
			context.takeScreenshot("party-06-hud-call");
			context.runOnClient(mc -> PartyChat.loadForTest(state(mc, true, true)));
			context.waitTicks(10);
			context.takeScreenshot("party-07-hud-call-and-incoming");
		}

		// The mod's settings: Microphone, Speakers and Noise Suppression with the devices this PC has.
		context.setScreen(() -> new com.orbitclient.gui.OrbitScreen(ModuleManager.get(PartyChatModule.class)));
		context.waitTicks(15);
		context.takeScreenshot("party-08-voice-settings");
		// A device picked, to see how its name fits.
		context.runOnClient(mc -> {
			var party = ModuleManager.get(PartyChatModule.class);
			var mics = com.orbitclient.voice.AudioDevices.inputs();
			if (mics.size() > 2) party.microphone.set(mics.get(2));
			var outs = com.orbitclient.voice.AudioDevices.outputs();
			if (outs.size() > 1) party.speakers.set(outs.get(1));
		});
		context.waitTicks(15);
		context.takeScreenshot("party-09-voice-devices-chosen");
		context.runOnClient(mc -> {
			var party = ModuleManager.get(PartyChatModule.class);
			party.microphone.reset();
			party.speakers.reset();
		});
		context.setScreen(() -> null);
		System.out.println("[PARTY] microphones: " + com.orbitclient.voice.AudioDevices.inputs() + " speakers: " + com.orbitclient.voice.AudioDevices.outputs());
	}

	/** Shows the PARTY tab of the open Friends screen (it remembers the last tab, so set it through the field). */
	private static void openPartyTab(net.minecraft.client.Minecraft mc) {
		try {
			var field = FriendsScreen.class.getDeclaredField("tab");
			field.setAccessible(true);
			for (Object constant : field.getType().getEnumConstants()) {
				if (constant.toString().equals("PARTY")) field.set(mc.screen, constant);
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** A /party/poll reply: optionally in a call with jeb_ and Notch (Dinnerbone ringing), optionally Grumm calling. */
	private static com.google.gson.JsonObject state(net.minecraft.client.Minecraft mc, boolean inCall, boolean incoming) {
		String me = mc.getUser().getProfileId().toString();
		String party = inCall ? """
			{"id":"00000000000000aa","members":[
			  {"uuid":"%s","name":"You","slot":1,"connected":true},
			  {"uuid":"%s","name":"jeb_","slot":2,"connected":true},
			  {"uuid":"%s","name":"Notch","slot":3,"connected":false}],
			 "ringing":[{"uuid":"%s","name":"Dinnerbone"}]}""".formatted(me, JEB, NOTCH, DINNERBONE) : "null";
		String invites = incoming ? """
			[{"party":"00000000000000bb","from":{"uuid":"%s","name":"%s"},"members":2,"expiresIn":40000}]"""
			.formatted(inCall ? GRUMM : JEB, inCall ? "Grumm" : "jeb_") : "[]";
		return JsonParser.parseString("{\"party\":" + party + ",\"voice\":null,\"invites\":" + invites + "}").getAsJsonObject();
	}
}
