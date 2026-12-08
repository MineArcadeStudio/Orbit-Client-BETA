package com.orbitclient.voice;

/**
 * Takes steady background noise (fans, hum, hiss, a busy room) out of the microphone before it's sent. A short-time
 * Fourier transform (1024-sample windows, 50% overlap, square-root Hann on both sides) splits each moment of sound into
 * frequency bands; each band's noise level is followed from its quietest moments, and each band is turned down by a
 * Wiener gain from its estimated speech-to-noise ratio (decision-directed, which keeps the leftover noise from
 * "twinkling"). Voice comes through; what's left of the noise is turned down to a floor set by the strength.
 *
 * <p>Pure Java, about 21 ms of delay. Fed and read in Party Chat's 20 ms frames; one instance per microphone, not
 * thread-safe.
 */
public final class NoiseSuppressor {
	private static final int N = 1024, HOP = N / 2, BINS = N / 2 + 1;
	/** Blocks spent learning the noise before turning anything down (about half a second). */
	private static final int LEARN_BLOCKS = 48;

	private final float[] window = new float[N];
	private final float[] input = new float[N];
	private final float[] overlap = new float[N];
	private final float[] re = new float[N], im = new float[N];
	private final float[] noise = new float[BINS], smoothed = new float[BINS];
	private final float[] lastGain = new float[BINS], lastPost = new float[BINS], gain = new float[BINS];
	private final float[] pending = new float[N * 4];
	private int pendingCount;
	private final float[] ready = new float[N * 4];
	private int readyStart, readyCount;
	private int blocks;

	public NoiseSuppressor() {
		for (int i = 0; i < N; i++) window[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
		java.util.Arrays.fill(lastGain, 1f);
		java.util.Arrays.fill(lastPost, 1f);
		// The first output is this much silence: the delay the overlap needs.
		readyCount = N - HOP;
	}

	/**
	 * Cleans one frame in place. {@code floor} is the lowest gain for a band with only noise in it (0.1 is -20 dB);
	 * {@code overSubtract} above 1 treats the noise as louder than measured, for a stronger cut.
	 */
	public void process(float[] frame, float floor, float overSubtract) {
		System.arraycopy(frame, 0, pending, pendingCount, frame.length);
		pendingCount += frame.length;
		while (pendingCount >= HOP) {
			System.arraycopy(input, HOP, input, 0, N - HOP);
			System.arraycopy(pending, 0, input, N - HOP, HOP);
			System.arraycopy(pending, HOP, pending, 0, pendingCount - HOP);
			pendingCount -= HOP;
			block(floor, overSubtract);
		}
		for (int i = 0; i < frame.length; i++) {
			frame[i] = ready[readyStart + i];
		}
		readyStart += frame.length;
		readyCount -= frame.length;
		System.arraycopy(ready, readyStart, ready, 0, readyCount);
		readyStart = 0;
	}

	private void block(float floor, float overSubtract) {
		for (int i = 0; i < N; i++) {
			re[i] = input[i] * window[i];
			im[i] = 0f;
		}
		fft(re, im, false);
		blocks++;
		for (int k = 0; k < BINS; k++) {
			float power = re[k] * re[k] + im[k] * im[k] + 1e-9f;
			smoothed[k] = blocks == 1 ? power : 0.7f * smoothed[k] + 0.3f * power;
			if (blocks <= LEARN_BLOCKS) {
				// Learning: the average of the first half second (people rarely talk the moment a call connects).
				noise[k] = blocks == 1 ? power : noise[k] + (power - noise[k]) / blocks;
			} else if (smoothed[k] < noise[k]) {
				noise[k] = 0.8f * noise[k] + 0.2f * smoothed[k]; // quieter: follow it down quickly
			} else {
				noise[k] *= 1.0025f; // louder: creep up (about 2 dB a second), so speech isn't mistaken for noise
			}
			float post = power / (noise[k] * overSubtract);
			float prior = 0.98f * lastGain[k] * lastGain[k] * lastPost[k] + 0.02f * Math.max(post - 1f, 0f);
			gain[k] = Math.max(floor, prior / (1f + prior));
			lastPost[k] = post;
		}
		boolean learning = blocks <= LEARN_BLOCKS;
		for (int k = 0; k < BINS; k++) {
			// A little smoothing across neighbouring bands softens the leftover noise.
			float g = k == 0 || k == BINS - 1 ? gain[k] : 0.25f * gain[k - 1] + 0.5f * gain[k] + 0.25f * gain[k + 1];
			if (learning) g = 1f;
			lastGain[k] = g;
			re[k] *= g;
			im[k] *= g;
			if (k > 0 && k < N / 2) {
				re[N - k] = re[k];
				im[N - k] = -im[k];
			}
		}
		fft(re, im, true);
		for (int i = 0; i < N; i++) overlap[i] += re[i] / N * window[i];
		System.arraycopy(overlap, 0, ready, readyStart + readyCount, HOP);
		readyCount += HOP;
		System.arraycopy(overlap, HOP, overlap, 0, N - HOP);
		java.util.Arrays.fill(overlap, N - HOP, N, 0f);
	}

	/** In-place radix-2 FFT; {@code inverse} skips the 1/N, which block() applies. */
	private static void fft(float[] re, float[] im, boolean inverse) {
		int n = re.length;
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) j ^= bit;
			j ^= bit;
			if (i < j) {
				float t = re[i]; re[i] = re[j]; re[j] = t;
				t = im[i]; im[i] = im[j]; im[j] = t;
			}
		}
		for (int len = 2; len <= n; len <<= 1) {
			double angle = 2 * Math.PI / len * (inverse ? 1 : -1);
			float wr = (float) Math.cos(angle), wi = (float) Math.sin(angle);
			for (int i = 0; i < n; i += len) {
				float cr = 1f, ci = 0f;
				for (int j = 0; j < len / 2; j++) {
					int a = i + j, b = a + len / 2;
					float xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
					re[b] = re[a] - xr;
					im[b] = im[a] - xi;
					re[a] += xr;
					im[a] += xi;
					float next = cr * wr - ci * wi;
					ci = cr * wi + ci * wr;
					cr = next;
				}
			}
		}
	}
}
