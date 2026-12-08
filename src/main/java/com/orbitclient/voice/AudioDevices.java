package com.orbitclient.voice;

import java.util.ArrayList;
import java.util.List;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * The microphones and speakers Java Sound can open for Party Chat, by name. "Default" follows the device set in
 * Windows' sound settings. The lists are read again at most every few seconds, so plugging in a headset shows up.
 */
public final class AudioDevices {
	public static final String DEFAULT = "Default";
	private static final long REFRESH_MS = 3000;
	private static final AudioFormat FORMAT = new AudioFormat(VoiceLink.RATE, 16, 1, true, false);
	private static volatile List<String> inputs = List.of(DEFAULT), outputs = List.of(DEFAULT);
	private static volatile long readAt;

	private AudioDevices() {
	}

	public static List<String> inputs() {
		refresh();
		return inputs;
	}

	public static List<String> outputs() {
		refresh();
		return outputs;
	}

	/** Opens a microphone line on the named device, or the default one if it's "Default" or gone. */
	public static TargetDataLine microphone(String name) throws Exception {
		return (TargetDataLine) line(name, TargetDataLine.class);
	}

	/** Opens a speaker line on the named device, or the default one if it's "Default" or gone. */
	public static SourceDataLine speaker(String name) throws Exception {
		return (SourceDataLine) line(name, SourceDataLine.class);
	}

	/** A clip (for the ringtone) on the named speakers, or the default ones if it's "Default" or gone. */
	public static javax.sound.sampled.Clip clip(String name) throws Exception {
		if (name != null && !name.equals(DEFAULT)) {
			for (Mixer.Info mixer : AudioSystem.getMixerInfo()) {
				if (!clean(mixer.getName()).equals(name)) continue;
				Mixer m = AudioSystem.getMixer(mixer);
				if (m.isLineSupported(new Line.Info(javax.sound.sampled.Clip.class))) return (javax.sound.sampled.Clip) m.getLine(new Line.Info(javax.sound.sampled.Clip.class));
			}
		}
		return AudioSystem.getClip();
	}

	private static Line line(String name, Class<? extends Line> type) throws Exception {
		DataLine.Info info = new DataLine.Info(type, FORMAT);
		if (name != null && !name.equals(DEFAULT)) {
			for (Mixer.Info mixer : AudioSystem.getMixerInfo()) {
				if (!clean(mixer.getName()).equals(name)) continue;
				Mixer m = AudioSystem.getMixer(mixer);
				if (m.isLineSupported(info)) return m.getLine(info);
			}
		}
		return AudioSystem.getLine(info);
	}

	private static synchronized void refresh() {
		long now = System.currentTimeMillis();
		if (now - readAt < REFRESH_MS) return;
		readAt = now;
		List<String> in = new ArrayList<>(), out = new ArrayList<>();
		in.add(DEFAULT);
		out.add(DEFAULT);
		try {
			DataLine.Info mic = new DataLine.Info(TargetDataLine.class, FORMAT), speaker = new DataLine.Info(SourceDataLine.class, FORMAT);
			for (Mixer.Info info : AudioSystem.getMixerInfo()) {
				String name = clean(info.getName());
				// Windows' own "default device" entries: that's what Default already is.
				if (name.startsWith("Primary Sound")) continue;
				Mixer mixer = AudioSystem.getMixer(info);
				if (mixer.isLineSupported(mic) && !in.contains(name)) in.add(name);
				if (mixer.isLineSupported(speaker) && !out.contains(name)) out.add(name);
			}
		} catch (Exception | LinkageError e) {
			// No sound system: only Default.
		}
		inputs = List.copyOf(in);
		outputs = List.copyOf(out);
	}

	/** Java Sound reads some Windows device names in the wrong code page (Intel® shows as Intel�). */
	private static String clean(String name) {
		return name.replace("�", "").trim();
	}
}
