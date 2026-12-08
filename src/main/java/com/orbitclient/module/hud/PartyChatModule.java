package com.orbitclient.module.hud;

import com.orbitclient.gui.Heads;
import com.orbitclient.module.Category;
import com.orbitclient.module.HudModule;
import com.orbitclient.setting.BooleanSetting;
import com.orbitclient.setting.DeviceSetting;
import com.orbitclient.setting.KeybindSetting;
import com.orbitclient.setting.ModeSetting;
import com.orbitclient.setting.NumberSetting;
import com.orbitclient.social.Friends;
import com.orbitclient.social.PartyChat;
import com.orbitclient.util.Render2D;
import com.orbitclient.voice.AudioDevices;
import com.orbitclient.voice.VoiceLink;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

/**
 * Party Chat (beta): voice calls with friends on any server. Call from the Friends screen; this mod holds the
 * voice settings and keys, and draws the call on screen: who's in it and who's talking, and incoming calls
 * with the keys to answer them. Moved like any HUD mod in Edit HUD.
 */
public class PartyChatModule extends HudModule {
	private static final int TALKING = 0xFF43D17A, ROW = 14, WIDTH = 150;

	public final ModeSetting mode;
	public final KeybindSetting talkKey;
	public final KeybindSetting acceptKey;
	public final KeybindSetting declineKey;
	public final NumberSetting micVolume;
	public final NumberSetting speakerVolume;
	public final NumberSetting sensitivity;
	public final NumberSetting ringtoneVolume;
	public final DeviceSetting microphone;
	public final DeviceSetting speakers;
	public final ModeSetting noiseSuppression;
	public final BooleanSetting showOverlay;

	private boolean acceptWasDown, declineWasDown;
	private String answer = "";
	private long answerUntil;

	public PartyChatModule() {
		super("Party Chat", "Beta. Voice calls with friends on any server, up to 8 people. Windows only for now.", Category.SERVER, 0.70, 0.38);
		setIcon(Items.NOTE_BLOCK);
		markNew();
		setDefaultEnabled(true);
		// A new setting name (it was "Talk Mode", push to talk by default): everyone starts on voice activation, so
		// a call works without holding a key, like in the launcher.
		mode = add(new ModeSetting("How to Talk", "Voice Activation", "Voice Activation", "Push to Talk"));
		talkKey = add(new KeybindSetting("Push to Talk Key", GLFW.GLFW_KEY_B));
		acceptKey = add(new KeybindSetting("Answer Call Key", GLFW.GLFW_KEY_Y));
		declineKey = add(new KeybindSetting("Decline Call Key", GLFW.GLFW_KEY_N));
		microphone = add(new DeviceSetting("Microphone", AudioDevices.DEFAULT, AudioDevices::inputs));
		speakers = add(new DeviceSetting("Speakers", AudioDevices.DEFAULT, AudioDevices::outputs));
		noiseSuppression = add(new ModeSetting("Noise Suppression", "High", "Off", "Low", "High"));
		sensitivity = add(new NumberSetting("Voice Activation Level", 42, 20, 60, 1));
		micVolume = add(new NumberSetting("Microphone Volume", 100, 0, 200, 5));
		speakerVolume = add(new NumberSetting("Party Volume", 100, 0, 200, 5));
		ringtoneVolume = add(new NumberSetting("Ringtone Volume", 70, 0, 100, 5));
		showOverlay = add(new BooleanSetting("Show Call Overlay", true));
	}

	/** Runs every tick, on or off, so switching the mod off leaves the call. */
	public void tickAlways() {
		PartyChat.tick(isEnabled());
		VoiceLink voice = PartyChat.voice();
		boolean inGame = mc.screen == null;
		voice.pushToTalk = mode.is("Push to Talk");
		voice.pushToTalkDown = inGame && talkKey.isDown();
		voice.activationDb = -sensitivity.get().floatValue();
		voice.micGain = micVolume.get().floatValue() / 100f;
		voice.outputGain = speakerVolume.get().floatValue() / 100f;
		voice.inputDevice = microphone.get();
		voice.outputDevice = speakers.get();
		voice.noiseSuppression = noiseSuppression.is("Off") ? 0 : noiseSuppression.is("Low") ? 1 : 2;
		com.orbitclient.voice.Ringtone.device(speakers.get());
		PartyChat.ringVolume(ringtoneVolume.get().floatValue() / 100f);

		boolean accept = inGame && acceptKey.isDown(), decline = inGame && declineKey.isDown();
		PartyChat.Invite invite = PartyChat.latestInvite();
		if (invite == null && accept && !acceptWasDown && PartyChat.callInLauncher()) {
			// No call ringing: the answer key moves a call that's in Orbit Launcher to this game.
			answer = "Moving your call here...";
			answerUntil = System.currentTimeMillis() + 4000;
			PartyChat.moveHere(error -> answer(error == null ? "Your call is in Minecraft now" : error));
		} else if (invite != null && accept && !acceptWasDown) {
			answer = "Joining...";
			answerUntil = System.currentTimeMillis() + 4000;
			PartyChat.accept(invite, error -> answer(error == null ? "" : error));
		} else if (invite != null && decline && !declineWasDown) {
			PartyChat.decline(invite, error -> answer(error == null ? "" : error));
		}
		acceptWasDown = accept;
		declineWasDown = decline;
	}

	private void answer(String text) {
		answer = text;
		answerUntil = System.currentTimeMillis() + 4000;
	}

	@Override
	public boolean shouldRender() {
		return showOverlay.isOn() && (PartyChat.inParty() || PartyChat.latestInvite() != null);
	}

	private static final int PANEL = 0xC80E1118, EDGE = 0x30FFFFFF, BETA = 0xFFFFB020, PAD = 5;

	@Override
	public void render(GuiGraphics g, boolean editing) {
		PartyChat.Invite invite = PartyChat.latestInvite();
		boolean preview = editing && !PartyChat.inParty() && invite == null;
		int y = 0;
		if (invite != null) {
			y = inviteCard(g, invite) + 4;
		}
		if (PartyChat.inParty() || preview) {
			int h = callHeight(preview);
			Render2D.roundedRectBordered(g, 0, y, WIDTH, h, 5, PANEL, EDGE);
			// Header: live dot, name, beta badge, call length.
			Render2D.roundedRect(g, PAD, y + PAD + 2, 4, 4, 2, TALKING);
			Render2D.text(g, mc.font, "Party Chat", PAD + 7, y + PAD, 0xFFFFFFFF, true);
			String time = preview ? "2:31" : PartyChat.callTime();
			Render2D.text(g, mc.font, time, WIDTH - PAD - mc.font.width(time), y + PAD, 0xFF8A93A8, true);
			int ry = y + PAD + 13;
			if (preview) {
				String[] names = {"You", "Friend", "Another Friend"};
				for (int i = 0; i < names.length; i++) {
					boolean talking = i == 1;
					if (talking) Render2D.roundedRect(g, PAD - 1, ry - 1, 12, 12, 2, TALKING);
					Render2D.roundedRect(g, PAD, ry, 10, 10, 2, 0xFF3A4050);
					Render2D.text(g, mc.font, names[i], PAD + 15, ry + 1, talking ? TALKING : 0xFFFFFFFF, true);
					ry += ROW;
				}
				return;
			}
			VoiceLink voice = PartyChat.voice();
			for (PartyChat.Member m : PartyChat.members()) {
				boolean mine = m.uuid().equals(Friends.me());
				row(g, m.uuid(), mine ? "You" : m.name(), ry, PartyChat.talking(m), mine && (voice.muted || voice.deafened), false,
					mine && voice.deafened ? "deafened" : mine && voice.muted ? "muted" : "");
				ry += ROW;
			}
			for (Friends.Person p : PartyChat.ringing()) {
				row(g, p.uuid(), p.name(), ry, false, false, true, "ringing");
				ry += ROW;
			}
			String problem = voice.problem();
			if (PartyChat.callInLauncher()) {
				key(g, acceptKey.getKeyName(), "move call here", PAD, ry + 1, TALKING);
			} else if (!problem.isEmpty()) {
				Render2D.text(g, mc.font, fit(problem, WIDTH - PAD * 2), PAD, ry + 1, 0xFFFF7A6B, true);
			} else if (mode.is("Push to Talk")) {
				key(g, talkKey.getKeyName(), "hold to talk", PAD, ry + 1, 0xFF5A6478);
			}
			y += h + 4;
		}
		if (!answer.isEmpty() && System.currentTimeMillis() < answerUntil) {
			Render2D.text(g, mc.font, fit(answer, WIDTH), 0, y, BETA, true);
		}
	}

	/** An incoming call: who, and the keys that answer or decline it. Returns its height. */
	private int inviteCard(GuiGraphics g, PartyChat.Invite invite) {
		int h = 44;
		// A soft pulse on the edge while it rings.
		float pulse = (float) (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 180.0));
		Render2D.roundedRectBordered(g, 0, 0, WIDTH, h, 5, PANEL, Render2D.lerpColor(0x6043D17A, TALKING, pulse));
		Heads.draw(g, invite.from(), invite.fromName(), PAD, PAD, 20, 0xFFFFFFFF);
		String who = invite.fromName().isEmpty() ? "A friend" : invite.fromName();
		int tx = PAD + 25;
		Render2D.text(g, mc.font, fit(who, WIDTH - tx - PAD), tx, PAD, 0xFFFFFFFF, true);
		String sub = invite.members() > 1 ? "Group call · " + invite.members() + " people" : "is calling you";
		Render2D.text(g, mc.font, fit(sub, WIDTH - tx - PAD), tx, PAD + 10, 0xFFAEB6C8, true);
		int kx = key(g, acceptKey.getKeyName(), "answer", PAD, h - PAD - 10, TALKING);
		key(g, declineKey.getKeyName(), "decline", kx + 8, h - PAD - 10, 0xFFFF7A6B);
		return h;
	}

	/** A key cap and what it does. Returns the x after it. */
	private int key(GuiGraphics g, String key, String label, int x, int y, int color) {
		int kw = mc.font.width(key) + 6;
		Render2D.roundedRectBordered(g, x, y - 1, kw, 11, 2, 0xFF1C2130, color);
		Render2D.text(g, mc.font, key, x + 3, y + 1, 0xFFFFFFFF, false);
		Render2D.text(g, mc.font, label, x + kw + 3, y + 1, 0xFFAEB6C8, true);
		return x + kw + 3 + mc.font.width(label);
	}

	private void row(GuiGraphics g, UUID uuid, String name, int y, boolean talking, boolean muted, boolean ringing, String note) {
		if (talking) Render2D.roundedRect(g, PAD - 1, y - 1, 12, 12, 2, TALKING);
		Heads.draw(g, uuid, name, PAD, y, 10, ringing ? 0x80FFFFFF : 0xFFFFFFFF);
		String shown = name.isEmpty() ? uuid.toString().substring(0, 8) : name;
		int noteW = note.isEmpty() ? 0 : mc.font.width(note) + 4;
		int color = talking ? TALKING : ringing ? 0xFF7A7F8C : 0xFFFFFFFF;
		Render2D.text(g, mc.font, fit(shown, WIDTH - PAD * 2 - 15 - noteW), PAD + 15, y + 1, color, true);
		if (!note.isEmpty()) Render2D.text(g, mc.font, note, WIDTH - PAD - mc.font.width(note), y + 1, muted ? 0xFFFF7A6B : 0xFF7A7F8C, true);
	}

	private int callHeight(boolean preview) {
		int rows = preview ? 3 : PartyChat.members().size() + PartyChat.ringing().size();
		boolean note = !preview && (PartyChat.callInLauncher() || !PartyChat.voice().problem().isEmpty() || mode.is("Push to Talk"));
		return PAD + 13 + rows * ROW + (note ? 12 : 0) + PAD - 3;
	}

	private String fit(String text, int width) {
		if (mc.font.width(text) <= width) return text;
		while (text.length() > 1 && mc.font.width(text + "…") > width) text = text.substring(0, text.length() - 1);
		return text + "…";
	}

	@Override
	public int getWidth() {
		return WIDTH;
	}

	@Override
	public int getHeight() {
		boolean preview = PartyChat.latestInvite() == null && !PartyChat.inParty();
		int h = 0;
		if (PartyChat.latestInvite() != null) h += 48;
		if (PartyChat.inParty() || preview) h += callHeight(preview) + 4;
		return h + (answer.isEmpty() || System.currentTimeMillis() >= answerUntil ? 0 : 10);
	}
}
