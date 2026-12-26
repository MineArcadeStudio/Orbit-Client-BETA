package com.orbitclient.gui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.orbitclient.OrbitClient;
import com.orbitclient.social.PartyChat;
import com.orbitclient.util.Render2D;
import com.orbitclient.util.SmoothTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GIFs sent in chats (from Orbit Launcher's GIF picker, as "[gif:ID]"), shown as moving pictures in the Friends
 * screen. An ID in a message isn't trusted: it's looked up on Party Chat's server, which only answers for GIFs
 * GIPHY rates G, and only pictures from GIPHY's media servers are downloaded. Each GIF's frames become textures,
 * kept for the few most recent GIFs.
 */
public final class ChatGifs {
	public static final Pattern TOKEN = Pattern.compile("\\[gif:([A-Za-z0-9]{1,40})\\]");
	private static final Pattern MEDIA = Pattern.compile("https://media[0-9]?\\.giphy\\.com/[A-Za-z0-9/_.\\-?=&%]+");
	private static final int MAX_FRAMES = 48, MAX_SIDE = 160, MAX_BYTES = 3 << 20, MAX_SOURCE = 1024, KEEP = 24;
	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).followRedirects(HttpClient.Redirect.NEVER).build();
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "Orbit chat GIFs");
		t.setDaemon(true);
		return t;
	});

	/** A loaded GIF: one texture per frame, and when each frame ends (ms into the loop). */
	public record Gif(int width, int height, List<Identifier> frames, int[] ends) {
		Identifier frameAt(long now) {
			int total = ends[ends.length - 1];
			long t = total <= 0 ? 0 : now % total;
			for (int i = 0; i < ends.length; i++) if (t < ends[i]) return frames.get(i);
			return frames.get(frames.size() - 1);
		}
	}

	/** id -> Gif; a missing GIF (unsafe, gone, failed) is kept as null so it isn't asked for again. */
	private static final Map<String, Gif> LOADED = new LinkedHashMap<>(16, 0.75f, true);
	private static final java.util.Set<String> ASKED = new java.util.HashSet<>();
	private static int textures;

	private ChatGifs() {
	}

	/** The first GIF id in a message, or null. */
	public static String firstId(String text) {
		Matcher m = TOKEN.matcher(text);
		return m.find() ? m.group(1) : null;
	}

	/** The message without its GIF codes ("" when it was only a GIF). */
	public static String textWithout(String text) {
		return TOKEN.matcher(text).replaceAll("").strip();
	}

	/** The GIF if it's ready, starting to load it if not. Game thread. */
	public static Gif get(String id) {
		Gif gif = LOADED.get(id);
		if (gif != null || LOADED.containsKey(id)) return gif;
		if (ASKED.add(id)) WORKER.execute(() -> load(id));
		return null;
	}

	/** Whether this GIF turned out unavailable (not rated G, gone, or it failed to load). */
	public static boolean missing(String id) {
		return LOADED.containsKey(id) && LOADED.get(id) == null;
	}

	/** Draws the GIF's current frame scaled to {@code w} x {@code h}. */
	public static void draw(GuiGraphics g, Gif gif, int x, int y, int w, int h) {
		Identifier frame = gif.frameAt(System.currentTimeMillis());
		g.pose().pushMatrix();
		g.pose().translate(x, y);
		g.pose().scale(w / (float) gif.width(), h / (float) gif.height());
		g.blit(RenderPipelines.GUI_TEXTURED, frame, 0, 0, 0f, 0f, gif.width(), gif.height(), gif.width(), gif.height(), Render2D.a(0xFFFFFFFF));
		g.pose().popMatrix();
	}

	private static void load(String id) {
		Minecraft mc = Minecraft.getInstance();
		List<int[]> frames = new ArrayList<>();
		int[] size = new int[2];
		List<Integer> delays = new ArrayList<>();
		try {
			JsonObject reply = PartyChat.gifs(id);
			String url = null;
			for (JsonElement e : reply.getAsJsonArray("gifs")) {
				JsonObject gif = e.getAsJsonObject();
				if (id.equals(gif.get("id").getAsString())) url = gif.get("small").getAsString();
			}
			if (url == null || !MEDIA.matcher(url).matches()) throw new IllegalStateException("not available");
			HttpResponse<byte[]> r = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
				info -> HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(), ChatGifs::limited));
			if (r.statusCode() != 200 || r.body().length > MAX_BYTES) throw new IllegalStateException("download failed");
			decode(r.body(), frames, delays, size);
		} catch (Throwable e) {
			frames.clear();
		}
		mc.execute(() -> {
			if (frames.isEmpty()) {
				LOADED.put(id, null);
				return;
			}
			List<Identifier> ids = new ArrayList<>();
			int[] ends = new int[frames.size()];
			int t = 0;
			for (int f = 0; f < frames.size(); f++) {
				int[] px = frames.get(f);
				NativeImage img = new NativeImage(size[0], size[1], true);
				for (int y = 0; y < size[1]; y++) for (int x = 0; x < size[0]; x++) img.setPixel(x, y, px[y * size[0] + x]);
				Identifier tex = Identifier.fromNamespaceAndPath(OrbitClient.MOD_ID, "dynamic/gif/" + id.toLowerCase() + "_" + f + "_" + (textures++));
				mc.getTextureManager().register(tex, new SmoothTexture("gif " + id, img));
				ids.add(tex);
				t += delays.get(f);
				ends[f] = t;
			}
			LOADED.put(id, new Gif(size[0], size[1], ids, ends));
			// Forget the least recently shown GIFs.
			while (LOADED.size() > KEEP) {
				Iterator<Map.Entry<String, Gif>> it = LOADED.entrySet().iterator();
				Map.Entry<String, Gif> oldest = it.next();
				if (oldest.getValue() != null) for (Identifier frame : oldest.getValue().frames()) mc.getTextureManager().release(frame);
				ASKED.remove(oldest.getKey());
				it.remove();
			}
		});
	}

	/** Reads no more than one byte past the limit, so an endless download can't fill the memory. */
	private static byte[] limited(java.io.InputStream body) {
		try (java.io.InputStream in = body) {
			return in.readNBytes(MAX_BYTES + 1);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/** The GIF's frames as ARGB pixels, put together the way GIF players do (offsets and disposal), scaled down to fit. */
	private static void decode(byte[] bytes, List<int[]> out, List<Integer> delays, int[] size) throws Exception {
		try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
			Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
			if (!readers.hasNext()) throw new IllegalStateException("no GIF reader");
			ImageReader reader = readers.next();
			reader.setInput(in, false);
			int count = Math.min(MAX_FRAMES, reader.getNumImages(true));
			for (int i = 0; i < count; i++) {
				if (reader.getWidth(i) > MAX_SOURCE || reader.getHeight(i) > MAX_SOURCE) throw new IllegalStateException("too large");
			}
			BufferedImage first = reader.read(0);
			int w = first.getWidth(), h = first.getHeight();
			IIOMetadata stream = reader.getStreamMetadata();
			if (stream != null) {
				Node screen = child(stream.getAsTree("javax_imageio_gif_stream_1.0"), "LogicalScreenDescriptor");
				if (screen != null) {
					w = Math.max(w, attr(screen, "logicalScreenWidth", w));
					h = Math.max(h, attr(screen, "logicalScreenHeight", h));
				}
			}
			if (w > MAX_SOURCE || h > MAX_SOURCE) throw new IllegalStateException("too large");
			float scale = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
			int ow = Math.max(1, Math.round(w * scale)), oh = Math.max(1, Math.round(h * scale));
			BufferedImage canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			for (int i = 0; i < count; i++) {
				BufferedImage frame = i == 0 ? first : reader.read(i);
				Node tree = reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0");
				Node desc = child(tree, "ImageDescriptor"), control = child(tree, "GraphicControlExtension");
				int left = desc == null ? 0 : attr(desc, "imageLeftPosition", 0), top = desc == null ? 0 : attr(desc, "imageTopPosition", 0);
				String disposal = control == null ? "none" : control.getAttributes().getNamedItem("disposalMethod").getNodeValue();
				int delay = control == null ? 10 : attr(control, "delayTime", 10);
				BufferedImage before = disposal.equals("restoreToPrevious") ? copy(canvas) : null;
				Graphics2D g = canvas.createGraphics();
				g.drawImage(frame, left, top, null);
				g.dispose();
				BufferedImage scaled = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB);
				Graphics2D sg = scaled.createGraphics();
				sg.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				sg.drawImage(canvas, 0, 0, ow, oh, null);
				sg.dispose();
				out.add(scaled.getRGB(0, 0, ow, oh, null, 0, ow));
				// Browsers play very short delays at 100 ms.
				delays.add(delay <= 1 ? 100 : delay * 10);
				if (disposal.equals("restoreToBackgroundColor")) {
					Graphics2D clear = canvas.createGraphics();
					clear.setComposite(java.awt.AlphaComposite.Clear);
					clear.fillRect(left, top, frame.getWidth(), frame.getHeight());
					clear.dispose();
				} else if (before != null) {
					canvas = before;
				}
			}
			reader.dispose();
			size[0] = ow;
			size[1] = oh;
		}
	}

	private static BufferedImage copy(BufferedImage image) {
		BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = out.createGraphics();
		g.drawImage(image, 0, 0, null);
		g.dispose();
		return out;
	}

	private static Node child(Node node, String name) {
		for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) if (c.getNodeName().equals(name)) return c;
		return null;
	}

	private static int attr(Node node, String name, int fallback) {
		Node a = node.getAttributes().getNamedItem(name);
		try {
			return a == null ? fallback : Integer.parseInt(a.getNodeValue());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
