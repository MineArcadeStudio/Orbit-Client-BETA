package com.orbitclient.voice;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libc.LibCStdlib;

/**
 * Party Chat's ringtone, looping while a call waits to be answered. The sound (assets/orbitclient/sounds/
 * ringtone.ogg, the same one Orbit Launcher plays) is decoded once with the stb_vorbis that ships with Minecraft
 * and played on its own Java Sound line, so it needs no sound registered with the game (the same on every
 * Minecraft version). Starting and stopping never wait on the game thread.
 */
public final class Ringtone {
	private static final String FILE = "/assets/orbitclient/sounds/ringtone.ogg";
	private static Clip clip;
	private static boolean wanted, loading, failed;
	private static float volume = 0.7f;
	/** The speakers it rings on (Party Chat's Speakers setting), and the ones the loaded clip is on. */
	private static String device = AudioDevices.DEFAULT, clipDevice;

	private Ringtone() {
	}

	/** Starts ringing (or keeps ringing) at this volume, 0..1. */
	public static synchronized void play(float level) {
		volume = level;
		wanted = true;
		if (clip != null && !device.equals(clipDevice)) {
			// Other speakers chosen: load it again on those.
			clip.close();
			clip = null;
			failed = false;
		}
		if (failed) return;
		if (clip != null) {
			gain(clip, volume);
			if (!clip.isRunning()) {
				clip.setFramePosition(0);
				clip.loop(Clip.LOOP_CONTINUOUSLY);
			}
			return;
		}
		if (loading) return;
		loading = true;
		Thread t = new Thread(Ringtone::load, "Orbit ringtone");
		t.setDaemon(true);
		t.start();
	}

	/** Which speakers to ring on; takes effect the next time it rings. */
	public static synchronized void device(String name) {
		device = name;
	}

	public static synchronized void stop() {
		wanted = false;
		if (clip != null && clip.isRunning()) clip.stop();
	}

	private static void load() {
		Clip made = null;
		String on;
		synchronized (Ringtone.class) {
			on = device;
		}
		try (InputStream in = Ringtone.class.getResourceAsStream(FILE)) {
			if (in == null) throw new IllegalStateException("no " + FILE);
			byte[] ogg = in.readAllBytes();
			ByteBuffer data = MemoryUtil.memAlloc(ogg.length);
			byte[] pcmBytes;
			int channels, rate;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				data.put(ogg).flip();
				IntBuffer ch = stack.mallocInt(1), sr = stack.mallocInt(1);
				ShortBuffer pcm = STBVorbis.stb_vorbis_decode_memory(data, ch, sr);
				if (pcm == null) throw new IllegalStateException("can't decode the ringtone");
				channels = ch.get(0);
				rate = sr.get(0);
				pcmBytes = new byte[pcm.remaining() * 2];
				for (int i = 0, n = pcm.remaining(); i < n; i++) {
					short v = pcm.get(i);
					pcmBytes[i * 2] = (byte) v;
					pcmBytes[i * 2 + 1] = (byte) (v >> 8);
				}
				LibCStdlib.free(pcm);
			} finally {
				MemoryUtil.memFree(data);
			}
			made = AudioDevices.clip(on);
			made.open(new AudioFormat(rate, 16, channels, true, false), pcmBytes, 0, pcmBytes.length);
		} catch (Throwable e) {
			if (made != null) made.close();
			made = null;
		}
		synchronized (Ringtone.class) {
			loading = false;
			if (made == null) {
				failed = true;
				return;
			}
			clip = made;
			clipDevice = on;
			if (wanted) play(volume);
		}
	}

	private static void gain(Clip c, float level) {
		try {
			FloatControl control = (FloatControl) c.getControl(FloatControl.Type.MASTER_GAIN);
			float db = level <= 0.0001f ? control.getMinimum() : (float) (20 * Math.log10(level));
			control.setValue(Math.max(control.getMinimum(), Math.min(control.getMaximum(), db)));
		} catch (IllegalArgumentException e) {
			// This line has no volume control: it plays at full volume.
		}
	}
}
