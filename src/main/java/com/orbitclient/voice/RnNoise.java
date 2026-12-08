package com.orbitclient.voice;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Party Chat's noise suppression: RNNoise, the neural denoiser Crispy uses (through the nnnoiseless crate), ported
 * line for line from nnnoiseless 0.5 (BSD-3-Clause, see orbitclient/rnnoise-LICENSE.txt) so it runs in plain Java on
 * every Minecraft version, with no native libraries. A small recurrent network looks at 22 frequency bands of each
 * 10 ms and turns down the ones that hold noise (fans, typing, hum, traffic) while keeping voices.
 *
 * <p>Takes 48 kHz mono samples in 16-bit range, 480 at a time; the output is 480 samples (10 ms) behind the input.
 * One instance per microphone: it keeps state between frames.
 */
public final class RnNoise {
	public static final int FRAME_SIZE = 480;
	private static final int WINDOW_SIZE = 2 * FRAME_SIZE;
	private static final int FREQ_SIZE = FRAME_SIZE + 1;
	private static final int NB_BANDS = 22;
	private static final int CEPS_MEM = 8;
	private static final int NB_DELTA_CEPS = 6;
	private static final int NB_FEATURES = NB_BANDS + 3 * NB_DELTA_CEPS + 2;
	private static final int PITCH_MIN_PERIOD = 60;
	private static final int PITCH_MAX_PERIOD = 768;
	private static final int PITCH_FRAME_SIZE = 960;
	private static final int PITCH_BUF_SIZE = PITCH_MAX_PERIOD + PITCH_FRAME_SIZE;
	private static final int[] EBAND_5MS = {0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 20, 24, 28, 34, 40, 48, 60, 78, 100};

	// ---------------------------------------------------------------- shared tables and the model

	private static final float[] WINDOW = new float[WINDOW_SIZE];
	private static final float WNORM;
	private static final float[] DCT_TABLE = new float[NB_BANDS * NB_BANDS];
	private static final Fft FFT = new Fft(WINDOW_SIZE, new int[]{4, 4, 4, 3, 5});
	private static volatile Model model;

	static {
		for (int i = 0; i < FRAME_SIZE; i++) {
			double s = Math.sin(0.5 * Math.PI * (i + 0.5) / FRAME_SIZE);
			float w = (float) Math.sin(0.5 * Math.PI * s * s);
			WINDOW[i] = w;
			WINDOW[WINDOW_SIZE - i - 1] = w;
		}
		float sum = 0;
		for (float w : WINDOW) sum += w * w;
		WNORM = 1f / sum;
		for (int i = 0; i < NB_BANDS; i++) {
			for (int j = 0; j < NB_BANDS; j++) {
				DCT_TABLE[i * NB_BANDS + j] = (float) Math.cos((i + 0.5) * j * Math.PI / NB_BANDS);
				if (j == 0) DCT_TABLE[i * NB_BANDS + j] *= (float) Math.sqrt(0.5f);
			}
		}
	}

	/** Loads the network (once); throws if the weights are missing from the jar. */
	private static Model model() {
		Model m = model;
		if (m == null) {
			synchronized (RnNoise.class) {
				if (model == null) model = Model.load();
				m = model;
			}
		}
		return m;
	}

	// ---------------------------------------------------------------- state

	private final Model net = model();
	private final float[] lastg = new float[NB_BANDS];
	private final float[] vadState = new float[net.vadGru.neurons];
	private final float[] noiseState = new float[net.noiseGru.neurons];
	private final float[] denoiseState = new float[net.denoiseGru.neurons];

	private final float[] inputMem = new float[PITCH_BUF_SIZE];
	private final float[][] cepstralMem = new float[CEPS_MEM][NB_BANDS];
	private int memId;
	private final float[] memHpX = new float[2];
	private final float[] synthesisMem = new float[FRAME_SIZE];
	private final float[] windowBuf = new float[WINDOW_SIZE];
	/** Spectra of the frame (x) and of the frame one pitch period back (p): re/im pairs, FREQ_SIZE bins. */
	private final float[] x = new float[2 * FREQ_SIZE], p = new float[2 * FREQ_SIZE];
	private final float[] ex = new float[NB_BANDS], ep = new float[NB_BANDS], exp = new float[NB_BANDS];
	private final float[] features = new float[NB_FEATURES];

	private int lastPeriod;
	private float lastGain;
	private final float[] pitchBuf = new float[PITCH_BUF_SIZE / 2];
	private final float[] scratch = new float[PITCH_MAX_PERIOD + 1];
	private final float[] scratch2 = new float[PITCH_FRAME_SIZE / 4];
	private final float[] scratch3 = new float[(PITCH_MAX_PERIOD - 3 * PITCH_MIN_PERIOD) / 2];

	// Per-frame scratch, kept to avoid garbage in the voice thread.
	private final float[] g = new float[NB_BANDS], gf = new float[FREQ_SIZE], rf = new float[FREQ_SIZE];
	private final float[] fftRe = new float[WINDOW_SIZE], fftIm = new float[WINDOW_SIZE];
	private final float[] buf = new float[384], denoiseBuf = new float[384];
	private float vad;

	/** Whether the network's weights are in the jar (always, unless the jar is damaged). */
	public static boolean available() {
		try {
			model();
			return true;
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** The chance (0..1) that the last frame had speech in it. */
	public float voiceProbability() {
		return vad;
	}

	/**
	 * Denoises one 480-sample frame. {@code minGain} (0..1) is the least any band is turned down to: 0 is RNNoise as
	 * it is, higher lets some background through.
	 */
	public void processFrame(float[] out, int outOff, float[] in, int inOff, float minGain) {
		java.util.Arrays.fill(g, 0);
		java.util.Arrays.fill(gf, 1);
		shiftAndFilterInput(in, inOff);
		boolean silence = computeFrameFeatures();
		if (!silence) {
			vad = computeRnn();
			pitchFilter();
			for (int i = 0; i < NB_BANDS; i++) {
				g[i] = Math.max(g[i], 0.6f * lastg[i]);
				lastg[i] = g[i];
				if (g[i] < minGain) g[i] = minGain;
			}
			interpBandGain(gf, g);
			for (int i = 0; i < FREQ_SIZE; i++) {
				x[2 * i] *= gf[i];
				x[2 * i + 1] *= gf[i];
			}
		} else {
			vad = 0;
		}
		frameSynthesis(out, outOff);
	}

	// ---------------------------------------------------------------- features (features.rs)

	private void shiftAndFilterInput(float[] in, int off) {
		int newIdx = inputMem.length - FRAME_SIZE;
		System.arraycopy(inputMem, FRAME_SIZE, inputMem, 0, newIdx);
		// The high-pass biquad, in double like nnnoiseless.
		final double a0 = -1.99599f, a1 = 0.99600f, b0 = -2.0, b1 = 1.0;
		for (int i = 0; i < FRAME_SIZE; i++) {
			double x64 = in[off + i];
			double y64 = x64 + memHpX[0];
			memHpX[0] = (float) (memHpX[1] + (b0 * x64 - a0 * y64));
			memHpX[1] = (float) (b1 * x64 - a1 * y64);
			inputMem[newIdx + i] = (float) y64;
		}
	}

	private void transformInput(int lag, float[] spectrum, float[] energies) {
		int start = inputMem.length - (WINDOW_SIZE + lag);
		for (int i = 0; i < WINDOW_SIZE; i++) {
			fftRe[i] = inputMem[start + i] * WINDOW[i];
			fftIm[i] = 0;
		}
		FFT.forward(fftRe, fftIm);
		for (int k = 0; k < FREQ_SIZE; k++) {
			spectrum[2 * k] = fftRe[k] * WNORM;
			spectrum[2 * k + 1] = (k == 0 || k == FREQ_SIZE - 1) ? 0 : fftIm[k] * WNORM;
		}
		computeBandCorr(energies, spectrum, spectrum);
	}

	private boolean computeFrameFeatures() {
		float[] ly = new float[NB_BANDS];
		float[] tmp = new float[NB_BANDS];
		transformInput(0, x, ex);
		int pitch = findPitch();
		transformInput(pitch, p, ep);
		computeBandCorr(exp, x, p);
		for (int i = 0; i < NB_BANDS; i++) exp[i] /= (float) Math.sqrt(0.001f + ex[i] * ep[i]);
		dct(tmp, exp);
		for (int i = 0; i < NB_DELTA_CEPS; i++) features[NB_BANDS + 2 * NB_DELTA_CEPS + i] = tmp[i];
		features[NB_BANDS + 2 * NB_DELTA_CEPS] -= 1.3f;
		features[NB_BANDS + 2 * NB_DELTA_CEPS + 1] -= 0.9f;
		features[NB_BANDS + 3 * NB_DELTA_CEPS] = 0.01f * (pitch - 300f);
		float logMax = -2, follow = -2, e = 0;
		for (int i = 0; i < NB_BANDS; i++) {
			ly[i] = Math.max(Math.max((float) Math.log10(1e-2f + ex[i]), logMax - 7f), follow - 1.5f);
			logMax = Math.max(logMax, ly[i]);
			follow = Math.max(follow - 1.5f, ly[i]);
			e += ex[i];
		}
		if (e < 0.04f) {
			java.util.Arrays.fill(features, 0);
			return true;
		}
		dct(features, ly);
		features[0] -= 12f;
		features[1] -= 4f;
		int c0 = memId;
		int c1 = memId < 1 ? CEPS_MEM + memId - 1 : memId - 1;
		int c2 = memId < 2 ? CEPS_MEM + memId - 2 : memId - 2;
		System.arraycopy(features, 0, cepstralMem[c0], 0, NB_BANDS);
		memId++;
		float[] ceps0 = cepstralMem[c0], ceps1 = cepstralMem[c1], ceps2 = cepstralMem[c2];
		for (int i = 0; i < NB_DELTA_CEPS; i++) {
			features[i] = ceps0[i] + ceps1[i] + ceps2[i];
			features[NB_BANDS + i] = ceps0[i] - ceps2[i];
			features[NB_BANDS + NB_DELTA_CEPS + i] = ceps0[i] - 2f * ceps1[i] + ceps2[i];
		}
		float specVariability = 0;
		if (memId == CEPS_MEM) memId = 0;
		for (int i = 0; i < CEPS_MEM; i++) {
			float minDist = 1e15f;
			for (int j = 0; j < CEPS_MEM; j++) {
				float dist = 0;
				for (int k = 0; k < NB_BANDS; k++) {
					float t = cepstralMem[i][k] - cepstralMem[j][k];
					dist += t * t;
				}
				if (j != i) minDist = Math.min(minDist, dist);
			}
			specVariability += minDist;
		}
		features[NB_BANDS + 3 * NB_DELTA_CEPS + 1] = specVariability / CEPS_MEM - 2.1f;
		return false;
	}

	private void pitchFilter() {
		float[] r = new float[NB_BANDS];
		for (int i = 0; i < NB_BANDS; i++) {
			if (exp[i] > g[i]) {
				r[i] = 1f;
			} else {
				float expSq = exp[i] * exp[i], gSq = g[i] * g[i];
				r[i] = expSq * (1f - gSq) / (0.001f + gSq * (1f - expSq));
			}
			r[i] = (float) Math.sqrt(Math.max(0f, Math.min(1f, r[i])));
			r[i] *= (float) Math.sqrt(ex[i] / (1e-8f + ep[i]));
		}
		interpBandGain(rf, r);
		x[0] += p[0] * rf[0];
		// nnnoiseless adds the pitch-lagged spectrum to bins 1..478 only (not the last two).
		for (int k = 1; k < (WINDOW_SIZE - 1) / 2; k++) {
			x[2 * k] += p[2 * k] * rf[k];
			x[2 * k + 1] += p[2 * k + 1] * rf[k];
		}
		float[] newE = new float[NB_BANDS];
		computeBandCorr(newE, x, x);
		for (int i = 0; i < NB_BANDS; i++) r[i] = (float) Math.sqrt(ex[i] / (1e-8f + newE[i]));
		interpBandGain(rf, r);
		for (int k = 0; k < FREQ_SIZE; k++) {
			x[2 * k] *= rf[k];
			x[2 * k + 1] *= rf[k];
		}
	}

	private void frameSynthesis(float[] out, int off) {
		// The unnormalised inverse real FFT: the full (Hermitian) spectrum, conjugated, through the forward FFT.
		fftRe[0] = x[0];
		fftIm[0] = 0;
		int half = WINDOW_SIZE / 2;
		fftRe[half] = x[2 * half];
		fftIm[half] = 0;
		for (int k = 1; k < half; k++) {
			fftRe[k] = x[2 * k];
			fftIm[k] = -x[2 * k + 1];
			fftRe[WINDOW_SIZE - k] = x[2 * k];
			fftIm[WINDOW_SIZE - k] = x[2 * k + 1];
		}
		FFT.forward(fftRe, fftIm);
		for (int i = 0; i < WINDOW_SIZE; i++) windowBuf[i] = fftRe[i] / 2f * WINDOW[i];
		for (int i = 0; i < FRAME_SIZE; i++) {
			out[off + i] = windowBuf[i] + synthesisMem[i];
			synthesisMem[i] = windowBuf[FRAME_SIZE + i];
		}
	}

	private static void computeBandCorr(float[] out, float[] a, float[] b) {
		java.util.Arrays.fill(out, 0);
		for (int i = 0; i < NB_BANDS - 1; i++) {
			int bandSize = (EBAND_5MS[i + 1] - EBAND_5MS[i]) << 2;
			for (int j = 0; j < bandSize; j++) {
				float frac = (float) j / bandSize;
				int idx = (EBAND_5MS[i] << 2) + j;
				float corr = a[2 * idx] * b[2 * idx] + a[2 * idx + 1] * b[2 * idx + 1];
				out[i] += (1f - frac) * corr;
				out[i + 1] += frac * corr;
			}
		}
		out[0] *= 2f;
		out[NB_BANDS - 1] *= 2f;
	}

	private static void interpBandGain(float[] out, float[] bandE) {
		java.util.Arrays.fill(out, 0);
		for (int i = 0; i < NB_BANDS - 1; i++) {
			int bandSize = (EBAND_5MS[i + 1] - EBAND_5MS[i]) << 2;
			for (int j = 0; j < bandSize; j++) {
				float frac = (float) j / bandSize;
				out[(EBAND_5MS[i] << 2) + j] = (1f - frac) * bandE[i] + frac * bandE[i + 1];
			}
		}
	}

	private static void dct(float[] out, float[] in) {
		for (int i = 0; i < NB_BANDS; i++) {
			float sum = 0;
			for (int j = 0; j < NB_BANDS; j++) sum += in[j] * DCT_TABLE[j * NB_BANDS + i];
			out[i] = (float) (sum * Math.sqrt(2.0 / NB_BANDS));
		}
	}

	// ---------------------------------------------------------------- the network (rnn.rs)

	private float computeRnn() {
		java.util.Arrays.fill(buf, 0);
		java.util.Arrays.fill(denoiseBuf, 0);
		float[] vadOut = new float[1];
		Model m = net;
		int dense = m.inputDense.neurons;
		m.inputDense.compute(buf, features);
		m.vadGru.compute(vadState, buf);
		m.vadOutput.compute(vadOut, vadState);
		System.arraycopy(vadState, 0, buf, dense, vadState.length);
		System.arraycopy(features, 0, buf, dense + vadState.length, NB_FEATURES);
		m.noiseGru.compute(noiseState, buf);
		System.arraycopy(vadState, 0, denoiseBuf, 0, vadState.length);
		System.arraycopy(noiseState, 0, denoiseBuf, vadState.length, noiseState.length);
		System.arraycopy(features, 0, denoiseBuf, vadState.length + noiseState.length, NB_FEATURES);
		m.denoiseGru.compute(denoiseState, denoiseBuf);
		m.denoiseOutput.compute(g, denoiseState);
		return vadOut[0];
	}

	private static final float WEIGHTS_SCALE = 1f / 256f;
	private static final float[] TANSIG_TABLE = {
		0.000000f, 0.039979f, 0.079830f, 0.119427f, 0.158649f, 0.197375f, 0.235496f, 0.272905f, 0.309507f,
		0.345214f, 0.379949f, 0.413644f, 0.446244f, 0.477700f, 0.507977f, 0.537050f, 0.564900f, 0.591519f,
		0.616909f, 0.641077f, 0.664037f, 0.685809f, 0.706419f, 0.725897f, 0.744277f, 0.761594f, 0.777888f,
		0.793199f, 0.807569f, 0.821040f, 0.833655f, 0.845456f, 0.856485f, 0.866784f, 0.876393f, 0.885352f,
		0.893698f, 0.901468f, 0.908698f, 0.915420f, 0.921669f, 0.927473f, 0.932862f, 0.937863f, 0.942503f,
		0.946806f, 0.950795f, 0.954492f, 0.957917f, 0.961090f, 0.964028f, 0.966747f, 0.969265f, 0.971594f,
		0.973749f, 0.975743f, 0.977587f, 0.979293f, 0.980869f, 0.982327f, 0.983675f, 0.984921f, 0.986072f,
		0.987136f, 0.988119f, 0.989027f, 0.989867f, 0.990642f, 0.991359f, 0.992020f, 0.992631f, 0.993196f,
		0.993718f, 0.994199f, 0.994644f, 0.995055f, 0.995434f, 0.995784f, 0.996108f, 0.996407f, 0.996682f,
		0.996937f, 0.997172f, 0.997389f, 0.997590f, 0.997775f, 0.997946f, 0.998104f, 0.998249f, 0.998384f,
		0.998508f, 0.998623f, 0.998728f, 0.998826f, 0.998916f, 0.999000f, 0.999076f, 0.999147f, 0.999213f,
		0.999273f, 0.999329f, 0.999381f, 0.999428f, 0.999472f, 0.999513f, 0.999550f, 0.999585f, 0.999617f,
		0.999646f, 0.999673f, 0.999699f, 0.999722f, 0.999743f, 0.999763f, 0.999781f, 0.999798f, 0.999813f,
		0.999828f, 0.999841f, 0.999853f, 0.999865f, 0.999875f, 0.999885f, 0.999893f, 0.999902f, 0.999909f,
		0.999916f, 0.999923f, 0.999929f, 0.999934f, 0.999939f, 0.999944f, 0.999948f, 0.999952f, 0.999956f,
		0.999959f, 0.999962f, 0.999965f, 0.999968f, 0.999970f, 0.999973f, 0.999975f, 0.999977f, 0.999978f,
		0.999980f, 0.999982f, 0.999983f, 0.999984f, 0.999986f, 0.999987f, 0.999988f, 0.999989f, 0.999990f,
		0.999990f, 0.999991f, 0.999992f, 0.999992f, 0.999993f, 0.999994f, 0.999994f, 0.999994f, 0.999995f,
		0.999995f, 0.999996f, 0.999996f, 0.999996f, 0.999997f, 0.999997f, 0.999997f, 0.999997f, 0.999997f,
		0.999998f, 0.999998f, 0.999998f, 0.999998f, 0.999998f, 0.999998f, 0.999999f, 0.999999f, 0.999999f,
		0.999999f, 0.999999f, 0.999999f, 0.999999f, 0.999999f, 0.999999f, 0.999999f, 0.999999f, 0.999999f,
		0.999999f, 1.000000f, 1.000000f, 1.000000f, 1.000000f, 1.000000f, 1.000000f, 1.000000f, 1.000000f,
		1.000000f, 1.000000f, 1.000000f,
	};

	static float tansig(float x) {
		if (!(x < 8f)) return 1f;
		if (!(x > -8f)) return -1f;
		float sign = 1f;
		if (x < 0) {
			x = -x;
			sign = -1f;
		}
		float i = (float) Math.floor(0.5f + 25f * x);
		x -= 0.04f * i;
		float y = TANSIG_TABLE[(int) i];
		float dy = 1f - y * y;
		y = y + x * dy * (1f - y * x);
		return sign * y;
	}

	static float sigmoid(float x) {
		return 0.5f + 0.5f * tansig(0.5f * x);
	}

	private static float activate(int activation, float x) {
		switch (activation) {
			case 0: return tansig(x);
			case 1: return sigmoid(x);
			default: return Math.max(x, 0f);
		}
	}

	/** {@code out[0..n) += M[offset..offset+n) x input}, M stored one input after another with the given stride. */
	private static void mulAdd(byte[] data, int stride, int offset, int inputs, float[] out, int n, float[] input) {
		for (int c = 0; c < inputs; c++) {
			float in = input[c];
			int base = c * stride + offset;
			for (int j = 0; j < n; j++) out[j] += data[base + j] * in;
		}
	}

	private static final class Dense {
		final int inputs, neurons, activation;
		final byte[] weights, bias;

		Dense(int inputs, int neurons, int activation, byte[] weights, byte[] bias) {
			this.inputs = inputs;
			this.neurons = neurons;
			this.activation = activation;
			this.weights = weights;
			this.bias = bias;
		}

		void compute(float[] out, float[] input) {
			for (int i = 0; i < neurons; i++) out[i] = bias[i];
			mulAdd(weights, neurons, 0, inputs, out, neurons, input);
			for (int i = 0; i < neurons; i++) out[i] = activate(activation, out[i] * WEIGHTS_SCALE);
		}
	}

	private static final class Gru {
		final int inputs, neurons, activation;
		final byte[] inputWeights, recurrentWeights, bias;

		Gru(int inputs, int neurons, int activation, byte[] inputWeights, byte[] recurrentWeights, byte[] bias) {
			this.inputs = inputs;
			this.neurons = neurons;
			this.activation = activation;
			this.inputWeights = inputWeights;
			this.recurrentWeights = recurrentWeights;
			this.bias = bias;
		}

		void compute(float[] state, float[] input) {
			int n = neurons, stride = 3 * n;
			float[] z = new float[n], r = new float[n], h = new float[n];
			for (int i = 0; i < n; i++) z[i] = bias[i];
			mulAdd(inputWeights, stride, 0, inputs, z, n, input);
			mulAdd(recurrentWeights, stride, 0, n, z, n, state);
			for (int i = 0; i < n; i++) z[i] = sigmoid(WEIGHTS_SCALE * z[i]);

			for (int i = 0; i < n; i++) r[i] = bias[n + i];
			mulAdd(inputWeights, stride, n, inputs, r, n, input);
			mulAdd(recurrentWeights, stride, n, n, r, n, state);
			for (int i = 0; i < n; i++) r[i] = state[i] * sigmoid(WEIGHTS_SCALE * r[i]);

			for (int i = 0; i < n; i++) h[i] = bias[2 * n + i];
			mulAdd(inputWeights, stride, 2 * n, inputs, h, n, input);
			mulAdd(recurrentWeights, stride, 2 * n, n, h, n, r);
			for (int i = 0; i < n; i++) {
				float hh = activate(activation, WEIGHTS_SCALE * h[i]);
				state[i] = z[i] * state[i] + (1f - z[i]) * hh;
			}
		}
	}

	private static final class Model {
		final Dense inputDense, denoiseOutput, vadOutput;
		final Gru vadGru, noiseGru, denoiseGru;

		private Model(Dense inputDense, Gru vadGru, Gru noiseGru, Gru denoiseGru, Dense denoiseOutput, Dense vadOutput) {
			this.inputDense = inputDense;
			this.vadGru = vadGru;
			this.noiseGru = noiseGru;
			this.denoiseGru = denoiseGru;
			this.denoiseOutput = denoiseOutput;
			this.vadOutput = vadOutput;
		}

		/** Reads nnnoiseless's weights.rnn: the six layers one after another, as signed bytes. */
		static Model load() {
			byte[] bytes;
			try (InputStream in = RnNoise.class.getResourceAsStream("/orbitclient/rnnoise.rnn")) {
				if (in == null) throw new IllegalStateException("RNNoise weights missing");
				ByteArrayOutputStream all = new ByteArrayOutputStream();
				byte[] chunk = new byte[8192];
				for (int n; (n = in.read(chunk)) > 0; ) all.write(chunk, 0, n);
				bytes = all.toByteArray();
			} catch (IOException e) {
				throw new IllegalStateException("RNNoise weights unreadable", e);
			}
			int[] at = {0};
			Dense inputDense = readDense(bytes, at);
			Gru vad = readGru(bytes, at), noise = readGru(bytes, at), denoise = readGru(bytes, at);
			Dense denoiseOut = readDense(bytes, at), vadOut = readDense(bytes, at);
			if (at[0] != bytes.length || inputDense.inputs != NB_FEATURES || denoiseOut.neurons != NB_BANDS || vadOut.neurons != 1
				|| noise.inputs != NB_FEATURES + inputDense.neurons + vad.neurons
				|| denoise.inputs != NB_FEATURES + vad.neurons + noise.neurons || 3 * denoise.neurons > 384) {
				throw new IllegalStateException("RNNoise weights don't fit");
			}
			return new Model(inputDense, vad, noise, denoise, denoiseOut, vadOut);
		}

		private static byte[] take(byte[] b, int[] at, int len) {
			byte[] out = java.util.Arrays.copyOfRange(b, at[0], at[0] + len);
			if (at[0] + len > b.length) throw new IllegalStateException("RNNoise weights cut short");
			at[0] += len;
			return out;
		}

		private static Dense readDense(byte[] b, int[] at) {
			int inputs = b[at[0]], neurons = b[at[0] + 1], activation = b[at[0] + 2];
			at[0] += 3;
			byte[] weights = take(b, at, inputs * neurons);
			return new Dense(inputs, neurons, activation, weights, take(b, at, neurons));
		}

		private static Gru readGru(byte[] b, int[] at) {
			int inputs = b[at[0]], neurons = b[at[0] + 1], activation = b[at[0] + 2];
			at[0] += 3;
			byte[] in = take(b, at, 3 * inputs * neurons);
			byte[] rec = take(b, at, 3 * neurons * neurons);
			return new Gru(inputs, neurons, activation, in, rec, take(b, at, 3 * neurons));
		}
	}

	// ---------------------------------------------------------------- pitch (pitch.rs)

	private int findPitch() {
		pitchDownsample(inputMem, pitchBuf);
		int pitchIdx = PITCH_MAX_PERIOD - pitchSearch();
		removeDoubling(pitchIdx);
		return lastPeriod;
	}

	private int pitchSearch() {
		final int xLp = PITCH_MAX_PERIOD / 2; // offset of x_lp in pitchBuf
		final float[] y = pitchBuf;
		final int len = PITCH_FRAME_SIZE;
		final int maxPitch = PITCH_MAX_PERIOD - 3 * PITCH_MIN_PERIOD;
		float[] xLp4 = scratch2;
		float[] yLp4 = scratch;
		int yLp4Len = len / 4 + maxPitch / 4;
		float[] xcorr = scratch3;
		for (int j = 0; j < len / 4; j++) xLp4[j] = pitchBuf[xLp + 2 * j];
		for (int j = 0; j < yLp4Len; j++) yLp4[j] = y[2 * j];
		for (int i = 0; i < maxPitch / 4; i++) {
			float sum = 0;
			for (int j = 0; j < len / 4; j++) sum += xLp4[j] * yLp4[i + j];
			xcorr[i] = sum;
		}
		long best = findBestPitch(xcorr, maxPitch / 4, yLp4, len / 4);
		int bestPitch = (int) (best >> 32), secondBest = (int) best;
		for (int i = 0; i < maxPitch / 2; i++) {
			xcorr[i] = 0;
			if (Math.abs(i - 2 * bestPitch) > 2 && Math.abs(i - 2 * secondBest) > 2) continue;
			xcorr[i] = Math.max(innerProd(pitchBuf, xLp, y, i, len / 2), -1f);
		}
		bestPitch = (int) (findBestPitch(xcorr, maxPitch / 2, y, len / 2) >> 32);
		int offset = 0;
		if (bestPitch > 0 && bestPitch < maxPitch / 2 - 1) {
			float a = xcorr[bestPitch - 1], b = xcorr[bestPitch], c = xcorr[bestPitch + 1];
			if (c - a > 0.7f * (b - a)) offset = 1;
			else if (a - c > 0.7f * (b - c)) offset = -1;
		}
		return 2 * bestPitch - offset;
	}

	private static final int[] SECOND_CHECK = {0, 0, 3, 2, 3, 2, 5, 2, 3, 2, 3, 2, 5, 2, 3, 2};

	private void removeDoubling(int pitchIdx) {
		final float[] x = pitchBuf;
		final int minPeriod = PITCH_MIN_PERIOD / 2, maxPeriod = PITCH_MAX_PERIOD / 2, n = PITCH_FRAME_SIZE / 2;
		int t0 = Math.min(pitchIdx / 2, maxPeriod - 1);
		int prevPeriod = lastPeriod / 2;
		float[] yyLookup = scratch;
		int t = t0;
		float xx = innerProd(x, maxPeriod, x, maxPeriod, n);
		float xy = innerProd(x, maxPeriod, x, maxPeriod - t0, n);
		yyLookup[0] = xx;
		float yy = xx;
		for (int i = 1; i <= maxPeriod; i++) {
			yy += x[maxPeriod - i] * x[maxPeriod - i] - x[maxPeriod + n - i] * x[maxPeriod + n - i];
			yyLookup[i] = Math.max(yy, 0f);
		}
		yy = yyLookup[t0];
		float bestXy = xy, bestYy = yy;
		float g0 = pitchGain(xy, xx, yy);
		float gg = g0;
		for (int k = 2; k <= 15; k++) {
			int t1 = (2 * t0 + k) / (2 * k);
			if (t1 < minPeriod) break;
			int t1b;
			if (k == 2) t1b = t1 + t0 > maxPeriod ? t0 : t0 + t1;
			else t1b = (2 * SECOND_CHECK[k] * t0 + k) / (2 * k);
			xy = innerProd(x, maxPeriod, x, maxPeriod - t1, n);
			float xy2 = innerProd(x, maxPeriod, x, maxPeriod - t1b, n);
			xy = (xy + xy2) / 2f;
			yy = (yyLookup[t1] + yyLookup[t1b]) / 2f;
			float g1 = pitchGain(xy, xx, yy);
			float cont;
			if (Math.abs(t1 - prevPeriod) <= 1) cont = lastGain;
			else if (Math.abs(t1 - prevPeriod) <= 2 && 5 * k * k < t0) cont = lastGain / 2f;
			else cont = 0;
			float thresh;
			if (t1 < 3 * minPeriod) thresh = Math.max(0.85f * g0 - cont, 0.4f);
			else if (t1 < 2 * minPeriod) thresh = Math.max(0.9f * g0 - cont, 0.5f);
			else thresh = Math.max(0.7f * g0 - cont, 0.3f);
			if (g1 > thresh) {
				bestXy = xy;
				bestYy = yy;
				t = t1;
				gg = g1;
			}
		}
		bestXy = Math.max(bestXy, 0f);
		float pg = bestYy <= bestXy ? 1f : bestXy / (bestYy + 1f);
		float[] xc = new float[3];
		for (int k = 0; k < 3; k++) xc[k] = innerProd(x, maxPeriod, x, maxPeriod - (t + k - 1), n);
		int offset = 0;
		if (xc[2] - xc[0] > 0.7f * (xc[1] - xc[0])) offset = 1;
		else if (xc[0] - xc[2] > 0.7f * (xc[1] - xc[2])) offset = -1;
		pg = Math.min(pg, gg);
		lastPeriod = Math.max(2 * t + offset, PITCH_MIN_PERIOD);
		lastGain = pg;
	}

	/** inner_prod: four running sums, like nnnoiseless, for the same rounding. */
	private static float innerProd(float[] xs, int xOff, float[] ys, int yOff, int n) {
		float s0 = 0, s1 = 0, s2 = 0, s3 = 0;
		int n4 = n - n % 4;
		for (int i = 0; i < n4; i += 4) {
			s0 += xs[xOff + i] * ys[yOff + i];
			s1 += xs[xOff + i + 1] * ys[yOff + i + 1];
			s2 += xs[xOff + i + 2] * ys[yOff + i + 2];
			s3 += xs[xOff + i + 3] * ys[yOff + i + 3];
		}
		float sum = s0 + s1 + s2 + s3;
		for (int i = n4; i < n; i++) sum += xs[xOff + i] * ys[yOff + i];
		return sum;
	}

	/** The best and second-best pitch, packed as (best << 32) | second. */
	private static long findBestPitch(float[] xcorr, int count, float[] ys, int len) {
		float bestNum = -1, secondBestNum = -1, bestDen = 0, secondBestDen = 0;
		int bestPitch = 0, secondBestPitch = 1;
		float ySqNorm = 1;
		for (int i = 0; i < len; i++) ySqNorm += ys[i] * ys[i];
		for (int i = 0; i < count; i++) {
			float corr = xcorr[i];
			if (corr > 0) {
				float num = corr * corr;
				if (num * secondBestDen > secondBestNum * ySqNorm) {
					if (num * bestDen > bestNum * ySqNorm) {
						secondBestNum = bestNum;
						secondBestDen = bestDen;
						secondBestPitch = bestPitch;
						bestNum = num;
						bestDen = ySqNorm;
						bestPitch = i;
					} else {
						secondBestNum = num;
						secondBestDen = ySqNorm;
						secondBestPitch = i;
					}
				}
			}
			ySqNorm += ys[i + len] * ys[i + len] - ys[i] * ys[i];
			ySqNorm = Math.max(ySqNorm, 1f);
		}
		return ((long) bestPitch << 32) | (secondBestPitch & 0xffffffffL);
	}

	private static float pitchGain(float xy, float xx, float yy) {
		return xy / (float) Math.sqrt(1f + xx * yy);
	}

	private static void pitchDownsample(float[] x, float[] xLp) {
		float[] ac = new float[5];
		float[] lpc = new float[4];
		float[] lpc2 = new float[5];
		for (int i = 1; i < x.length / 2; i++) xLp[i] = ((x[2 * i - 1] + x[2 * i + 1]) / 2f + x[2 * i]) / 2f;
		xLp[0] = (x[1] / 2f + x[0]) / 2f;
		celtAutocorr(xLp, ac);
		ac[0] *= 1.0001f;
		for (int i = 1; i < 5; i++) ac[i] -= ac[i] * (0.008f * i) * (0.008f * i);
		lpc(lpc, ac);
		float tmp = 1f;
		for (int i = 0; i < 4; i++) {
			tmp *= 0.9f;
			lpc[i] *= tmp;
		}
		lpc2[0] = lpc[0] + 0.8f;
		lpc2[1] = lpc[1] + 0.8f * lpc[0];
		lpc2[2] = lpc[2] + 0.8f * lpc[1];
		lpc2[3] = lpc[3] + 0.8f * lpc[2];
		lpc2[4] = 0.8f * lpc[3];
		fir5(xLp, lpc2);
	}

	private static void celtAutocorr(float[] x, float[] ac) {
		int n = x.length, lag = ac.length - 1, fastN = n - lag;
		for (int k = 0; k < ac.length; k++) {
			float sum = 0;
			for (int j = 0; j < fastN; j++) sum += x[j] * x[j + k];
			ac[k] = sum;
		}
		for (int k = 0; k < ac.length; k++) {
			float d = 0;
			for (int i = k + fastN; i < n; i++) d += x[i] * x[i - k];
			ac[k] += d;
		}
	}

	private static void lpc(float[] lpc, float[] ac) {
		int p = lpc.length;
		float error = ac[0];
		java.util.Arrays.fill(lpc, 0);
		if (ac[0] == 0) return;
		for (int i = 0; i < p; i++) {
			float rr = 0;
			for (int j = 0; j < i; j++) rr += lpc[j] * ac[i - j];
			rr += ac[i + 1];
			float r = -rr / error;
			lpc[i] = r;
			for (int j = 0; j < (i + 1) / 2; j++) {
				float tmp1 = lpc[j], tmp2 = lpc[i - 1 - j];
				lpc[j] = tmp1 + r * tmp2;
				lpc[i - 1 - j] = tmp2 + r * tmp1;
			}
			error = error - r * r * error;
			if (error < 0.001f * ac[0]) return;
		}
	}

	private static void fir5(float[] xs, float[] num) {
		float m0 = 0, m1 = 0, m2 = 0, m3 = 0, m4 = 0;
		for (int i = 0; i < xs.length; i++) {
			float v = xs[i];
			float out = v + num[0] * m0 + num[1] * m1 + num[2] * m2 + num[3] * m3 + num[4] * m4;
			m4 = m3;
			m3 = m2;
			m2 = m1;
			m1 = m0;
			m0 = v;
			xs[i] = out;
		}
	}

	// ---------------------------------------------------------------- FFT

	/**
	 * The 960-point complex FFT (forward, unnormalised), as 64 x 15: fifteen radix-2 FFTs of 64 points, twiddles,
	 * then sixty-four 15-point DFTs from a table. Not thread-safe: each RnNoise is used by one thread, and this one
	 * keeps its scratch per thread.
	 */
	private static final class Fft {
		private static final int N1 = 64, N2 = 15, N = N1 * N2;
		private static final float[] COS = new float[N], SIN = new float[N];
		private static final float[] D15_COS = new float[N2 * N2], D15_SIN = new float[N2 * N2];
		private static final int[] BITREV = new int[N1];
		private final ThreadLocal<float[][]> work = ThreadLocal.withInitial(() -> new float[][]{new float[N], new float[N]});

		static {
			for (int i = 0; i < N; i++) {
				double a = -2 * Math.PI * i / N;
				COS[i] = (float) Math.cos(a);
				SIN[i] = (float) Math.sin(a);
			}
			for (int a = 0; a < N2; a++) {
				for (int b = 0; b < N2; b++) {
					D15_COS[a * N2 + b] = (float) Math.cos(-2 * Math.PI * ((a * b) % N2) / N2);
					D15_SIN[a * N2 + b] = (float) Math.sin(-2 * Math.PI * ((a * b) % N2) / N2);
				}
			}
			for (int i = 0; i < N1; i++) BITREV[i] = Integer.reverse(i) >>> (32 - 6);
		}

		Fft(int n, int[] unused) {
			if (n != N) throw new IllegalArgumentException("only " + N);
		}

		void forward(float[] re, float[] im) {
			float[][] w = work.get();
			float[] aRe = w[0], aIm = w[1]; // row n2 at [n2 * 64 .. +64)
			// 1. For each n2: the 64-point FFT of x[15 n1 + n2], times the twiddle W960^(n2 k1).
			for (int n2 = 0; n2 < N2; n2++) {
				int row = n2 * N1;
				for (int n1 = 0; n1 < N1; n1++) {
					aRe[row + BITREV[n1]] = re[N2 * n1 + n2];
					aIm[row + BITREV[n1]] = im[N2 * n1 + n2];
				}
				for (int len = 2; len <= N1; len <<= 1) {
					int half = len >> 1, step = N / len;
					for (int start = 0; start < N1; start += len) {
						for (int j = 0; j < half; j++) {
							float c = COS[j * step], s = SIN[j * step];
							int u = row + start + j, v = u + half;
							float vr = aRe[v] * c - aIm[v] * s, vi = aRe[v] * s + aIm[v] * c;
							aRe[v] = aRe[u] - vr;
							aIm[v] = aIm[u] - vi;
							aRe[u] += vr;
							aIm[u] += vi;
						}
					}
				}
				for (int k1 = 1; k1 < N1; k1++) {
					int e = n2 * k1;
					float c = COS[e], s = SIN[e];
					float r = aRe[row + k1], i = aIm[row + k1];
					aRe[row + k1] = r * c - i * s;
					aIm[row + k1] = r * s + i * c;
				}
			}
			// 2. For each k1: the 15-point DFT across n2 gives X[k1 + 64 k2].
			for (int k1 = 0; k1 < N1; k1++) {
				for (int k2 = 0; k2 < N2; k2++) {
					float sr = 0, si = 0;
					int t = k2 * N2;
					for (int n2 = 0; n2 < N2; n2++) {
						float c = D15_COS[t + n2], s = D15_SIN[t + n2];
						float r = aRe[n2 * N1 + k1], i = aIm[n2 * N1 + k1];
						sr += r * c - i * s;
						si += r * s + i * c;
					}
					re[k1 + N1 * k2] = sr;
					im[k1 + N1 * k2] = si;
				}
			}
		}
	}
}
