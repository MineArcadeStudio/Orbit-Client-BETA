package com.orbitclient.voice;

import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusSignal;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * Party Chat's voice: the microphone is read in 20 ms frames, Opus-encoded (Concentus, pure Java, so no native
 * library), sealed with AES-GCM and sent to the relay over UDP; what the relay passes on from the others is opened,
 * decoded and mixed into one speaker line. See the cosmetics server's PartyChat for the packet format.
 *
 * <p>Three daemon threads while connected: capture (mic, encode, send, keepalives), receive, and playback (mixer).
 * The settings below are written by the Party Chat mod's settings on the game thread and read by those threads.
 */
public final class VoiceLink {
	public static final int RATE = 48000, FRAME = 960; // 20 ms mono
	private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);
	private static final long KEEPALIVE_MS = 2000, SPEAKING_MS = 250, HANGOVER_MS = 300;
	private static final SecureRandom RANDOM = new SecureRandom();

	// Settings (game thread writes, voice threads read).
	public volatile boolean pushToTalk = true;
	public volatile boolean pushToTalkDown;
	public volatile boolean muted, deafened;
	public volatile float micGain = 1f, outputGain = 1f;
	/** Voice activation threshold in dBFS (-60 quiet room ... -20 only loud speech). */
	public volatile float activationDb = -42f;
	/** Microphone and speakers by name (see AudioDevices); a change reopens the line while connected. */
	public volatile String inputDevice = AudioDevices.DEFAULT, outputDevice = AudioDevices.DEFAULT;
	/** Noise suppression: 0 off, 1 low, 2 high. */
	public volatile int noiseSuppression = 2;

	private volatile Session session;
	private volatile String problem = "";

	/** Why voice isn't working (no microphone, relay unreachable...), or empty. */
	public String problem() {
		return problem;
	}

	public boolean connected() {
		return session != null;
	}

	/** Whether your microphone is being sent right now. */
	public boolean transmitting() {
		Session s = session;
		return s != null && System.currentTimeMillis() - s.lastSent < SPEAKING_MS;
	}

	/** Whether the party member with this voice slot is talking right now. */
	public boolean speaking(int slot) {
		Session s = session;
		if (s == null) return false;
		Speaker speaker = s.speakers.get(slot);
		return speaker != null && System.currentTimeMillis() - speaker.lastHeard < SPEAKING_MS;
	}

	/** Mic level 0..1 for the settings meter. */
	public float micLevel() {
		Session s = session;
		return s == null ? 0f : s.level;
	}

	public synchronized void start(String host, int port, int slot, byte[] key) {
		stop();
		try {
			session = new Session(new InetSocketAddress(host, port), slot, key);
			problem = "";
		} catch (Exception e) {
			problem = "Voice couldn't start: " + e.getMessage();
		}
	}

	public synchronized void stop() {
		Session s = session;
		session = null;
		if (s != null) s.close();
	}

	private static final class Speaker {
		final OpusDecoder decoder;
		final ArrayDeque<short[]> queue = new ArrayDeque<>();
		volatile long lastHeard;
		int lastSeq = -1;
		boolean started;

		Speaker() throws Exception {
			decoder = new OpusDecoder(RATE, 1);
		}
	}

	private final class Session {
		final InetSocketAddress relay;
		final int slot;
		final SecretKeySpec key;
		final DatagramSocket socket;
		final int prefix = RANDOM.nextInt();
		long counter;
		final Map<Integer, Speaker> speakers = new ConcurrentHashMap<>();
		volatile boolean open = true;
		volatile long lastSent;
		/** The relay's packet numbers heard lately (see fresh). */
		private final long[] heard = new long[128];
		private long heardHighest;
		private int heardPrefix;
		private boolean heardAny;
		volatile float level;
		TargetDataLine mic;
		SourceDataLine out;

		Session(InetSocketAddress relay, int slot, byte[] key) throws IOException {
			if (relay.isUnresolved()) throw new IOException("can't find the voice server");
			this.relay = relay;
			this.slot = slot;
			this.key = new SecretKeySpec(key, "AES");
			this.socket = new DatagramSocket();
			this.socket.setSoTimeout(1000);
			thread("Party Chat capture", this::capture);
			thread("Party Chat receive", this::receive);
			thread("Party Chat playback", this::playback);
		}

		void thread(String name, Runnable body) {
			Thread t = new Thread(() -> {
				try {
					body.run();
				} catch (Throwable e) {
					if (open) problem = name + " stopped: " + e;
				}
			}, name);
			t.setDaemon(true);
			t.start();
		}

		void close() {
			open = false;
			socket.close();
			if (mic != null) mic.close();
			if (out != null) out.close();
		}

		// -------------------------------------------------------- sending

		synchronized void send(byte[] plain) throws Exception {
			ByteBuffer header = ByteBuffer.allocate(17).put((byte) 1).putInt(slot).putInt(prefix).putLong(++counter);
			byte[] head = header.array();
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, head, 5, 12));
			cipher.updateAAD(head, 0, 5);
			byte[] sealed = cipher.doFinal(plain);
			byte[] packet = new byte[17 + sealed.length];
			System.arraycopy(head, 0, packet, 0, 17);
			System.arraycopy(sealed, 0, packet, 17, sealed.length);
			socket.send(new DatagramPacket(packet, packet.length, relay));
		}

		void keepalive() throws Exception {
			send(ByteBuffer.allocate(9).put((byte) 0).putLong(System.currentTimeMillis()).array());
		}

		void capture() {
			long lastKeepalive = 0;
			try {
				keepalive();
				lastKeepalive = System.currentTimeMillis();
			} catch (Exception e) {
				problem = "Can't reach the voice server";
			}
			OpusEncoder encoder;
			try {
				encoder = new OpusEncoder(RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP);
				encoder.setBitrate(24000);
				encoder.setSignalType(OpusSignal.OPUS_SIGNAL_VOICE);
				encoder.setUseInbandFEC(true);
				encoder.setPacketLossPercent(5);
				encoder.setComplexity(5);
			} catch (Exception e) {
				problem = "Voice encoder failed: " + e.getMessage();
				return;
			}
			String micName = openMic();
			RnNoise suppressor = newSuppressor();
			float[] clean = new float[FRAME];
			int suppression = noiseSuppression;
			byte[] raw = new byte[FRAME * 2];
			short[] pcm = new short[FRAME];
			float[] samples = new float[FRAME];
			byte[] opus = new byte[1275];
			int seq = 0;
			long voiceUntil = 0;
			while (open) {
				try {
					if (!inputDevice.equals(micName)) {
						// Another microphone chosen in the settings: switch to it, and start the denoiser afresh.
						if (mic != null) mic.close();
						micName = openMic();
						suppressor = newSuppressor();
					}
					if (noiseSuppression != suppression) {
						suppression = noiseSuppression;
						suppressor = newSuppressor();
					}
					if (mic == null) {
						Thread.sleep(200);
					} else {
						int read = 0;
						while (read < raw.length && open) read += mic.read(raw, read, raw.length - read);
						if (!open) break;
						double sum = 0;
						float gain = micGain;
						for (int i = 0; i < FRAME; i++) samples[i] = (short) ((raw[i * 2] & 0xff) | (raw[i * 2 + 1] << 8)) * gain;
						// RNNoise (the denoiser Crispy uses), before the level is measured, so background noise doesn't trip
						// voice activation either. Low lets a little of the background through; High takes all it can.
						if (suppression != 0 && suppressor != null) {
							float minGain = suppression == 1 ? 0.3f : 0f;
							for (int at = 0; at < FRAME; at += RnNoise.FRAME_SIZE) suppressor.processFrame(clean, at, samples, at, minGain);
							System.arraycopy(clean, 0, samples, 0, FRAME);
						}
						for (int i = 0; i < FRAME; i++) {
							pcm[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(samples[i])));
							sum += (double) pcm[i] * pcm[i];
						}
						double rms = Math.sqrt(sum / FRAME) / 32768.0;
						double db = rms <= 0 ? -100 : 20 * Math.log10(rms);
						level = (float) Math.max(0, Math.min(1, (db + 60) / 60));
						long now = System.currentTimeMillis();
						boolean send;
						if (muted || deafened) {
							send = false;
						} else if (pushToTalk) {
							send = pushToTalkDown;
						} else {
							if (db >= activationDb) voiceUntil = now + HANGOVER_MS;
							send = now < voiceUntil;
						}
						if (send) {
							int length = encoder.encode(pcm, 0, FRAME, opus, 0, opus.length);
							byte[] plain = new byte[3 + length];
							plain[0] = 1;
							plain[1] = (byte) (seq >> 8);
							plain[2] = (byte) seq;
							System.arraycopy(opus, 0, plain, 3, length);
							seq = (seq + 1) & 0xffff;
							send(plain);
							lastSent = now;
							lastKeepalive = now;
						}
					}
					long now = System.currentTimeMillis();
					if (now - lastKeepalive >= KEEPALIVE_MS) {
						keepalive();
						lastKeepalive = now;
					}
				} catch (InterruptedException e) {
					return;
				} catch (Exception e) {
					if (!open) return;
					problem = "Voice send failed: " + e.getMessage();
				}
			}
		}

		/** Opens the chosen microphone (the default one if it's gone); returns the name it was opened for. */
		/** A fresh RNNoise denoiser, or null if it can't run (its weights missing from a damaged jar): no suppression then. */
		RnNoise newSuppressor() {
			try {
				return new RnNoise();
			} catch (RuntimeException | LinkageError e) {
				return null;
			}
		}

		String openMic() {
			String name = inputDevice;
			try {
				mic = AudioDevices.microphone(name);
				mic.open(FORMAT, FRAME * 2 * 4);
				mic.start();
				if (problem.startsWith("No microphone")) problem = "";
			} catch (Exception e) {
				mic = null;
				problem = "No microphone found (you can still listen)";
			}
			return name;
		}

		/** Opens the chosen speakers (the default ones if they're gone); returns the name they were opened for. */
		String openSpeakers() {
			String name = outputDevice;
			try {
				out = AudioDevices.speaker(name);
				out.open(FORMAT, FRAME * 2 * 6);
				out.start();
				if (problem.startsWith("No speakers")) problem = "";
			} catch (Exception e) {
				out = null;
				problem = "No speakers or headphones found";
			}
			return name;
		}

		// -------------------------------------------------------- receiving

		void receive() {
			byte[] buffer = new byte[1500];
			DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
			short[] pcm = new short[FRAME * 6];
			while (open) {
				try {
					packet.setLength(buffer.length);
					socket.receive(packet);
				} catch (java.net.SocketTimeoutException e) {
					continue;
				} catch (IOException e) {
					return;
				}
				int length = packet.getLength();
				if (length < 17 + 16 || buffer[0] != 2) continue;
				int speakerSlot = ByteBuffer.wrap(buffer, 1, 4).getInt();
				byte[] plain;
				try {
					Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
					cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, buffer, 5, 12));
					cipher.updateAAD(buffer, 0, 5);
					plain = cipher.doFinal(buffer, 17, length - 17);
				} catch (Exception e) {
					continue; // not for us, or damaged
				}
				if (!fresh(ByteBuffer.wrap(buffer, 5, 4).getInt(), ByteBuffer.wrap(buffer, 9, 8).getLong())) continue;
				if (plain.length == 0) continue;
				if (plain[0] == 2) {
					// The relay checking that this address is ours before it sends voice here: send the token back.
					if (speakerSlot == 0 && plain.length == 17) {
						try {
							send(plain);
						} catch (Exception ignored) {
						}
					}
					continue;
				}
				if (plain.length < 4 || plain[0] != 1 || deafened) continue;
				try {
					Speaker speaker = speakers.get(speakerSlot);
					if (speaker == null) {
						speaker = new Speaker();
						speakers.put(speakerSlot, speaker);
					}
					int seq = ((plain[1] & 0xff) << 8) | (plain[2] & 0xff);
					synchronized (speaker) {
						if (speaker.lastSeq >= 0) {
							int gap = (seq - speaker.lastSeq) & 0xffff;
							if (gap == 0 || gap > 0x8000) continue; // duplicate or late
							// One frame lost: rebuild it from the forward error correction in this one.
							if (gap == 2) {
								int n = speaker.decoder.decode(plain, 3, plain.length - 3, pcm, 0, FRAME, true);
								if (n > 0) enqueue(speaker, pcm, n);
							}
						}
						speaker.lastSeq = seq;
						int n = speaker.decoder.decode(plain, 3, plain.length - 3, pcm, 0, pcm.length, false);
						if (n > 0) enqueue(speaker, pcm, n);
					}
					speaker.lastHeard = System.currentTimeMillis();
				} catch (Exception | AssertionError e) {
					// A bad frame is skipped (the Opus decoder reports some with an AssertionError).
				}
			}
		}

		/**
		 * True once for each packet from the relay, so a recorded one can't be played to us again. The relay numbers
		 * everything it sends us during a call, with the same prefix throughout. Only the receiving thread calls this.
		 */
		private boolean fresh(int prefix, long counter) {
			if (!heardAny) {
				heardAny = true;
				heardPrefix = prefix;
			}
			if (prefix != heardPrefix || counter <= 0 || counter <= heardHighest - heard.length) return false;
			int at = (int) (counter % heard.length);
			if (heard[at] == counter) return false;
			heard[at] = counter;
			heardHighest = Math.max(heardHighest, counter);
			return true;
		}

		void enqueue(Speaker speaker, short[] pcm, int samples) {
			for (int at = 0; at + FRAME <= samples; at += FRAME) {
				short[] frame = new short[FRAME];
				System.arraycopy(pcm, at, frame, 0, FRAME);
				speaker.queue.addLast(frame);
			}
			while (speaker.queue.size() > 10) speaker.queue.pollFirst(); // fell behind: catch up
		}

		// -------------------------------------------------------- playback

		void playback() {
			String speakerName = openSpeakers();
			int[] mix = new int[FRAME];
			byte[] bytes = new byte[FRAME * 2];
			while (open) {
				if (!outputDevice.equals(speakerName)) {
					if (out != null) out.close();
					speakerName = openSpeakers();
				}
				java.util.Arrays.fill(mix, 0);
				long now = System.currentTimeMillis();
				for (Map.Entry<Integer, Speaker> entry : speakers.entrySet()) {
					Speaker speaker = entry.getValue();
					short[] frame;
					synchronized (speaker) {
						// A little buffer (40 ms) before playing smooths out uneven arrival.
						if (!speaker.started && speaker.queue.size() >= 2) speaker.started = true;
						frame = speaker.started ? speaker.queue.pollFirst() : null;
						if (frame == null) speaker.started = false;
					}
					if (frame != null) for (int i = 0; i < FRAME; i++) mix[i] += frame[i];
					if (now - speaker.lastHeard > 60_000) speakers.remove(entry.getKey());
				}
				float gain = deafened ? 0f : outputGain;
				for (int i = 0; i < FRAME; i++) {
					int v = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(mix[i] * gain)));
					bytes[i * 2] = (byte) v;
					bytes[i * 2 + 1] = (byte) (v >> 8);
				}
				SourceDataLine line = out;
				if (line != null) {
					line.write(bytes, 0, bytes.length); // blocks: paces this loop at real time
				} else {
					try {
						Thread.sleep(20);
					} catch (InterruptedException e) {
						return;
					}
				}
			}
		}
	}
}
