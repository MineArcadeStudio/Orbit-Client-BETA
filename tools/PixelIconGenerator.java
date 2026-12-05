import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Orbit Client's menu icons as 16x16 pixel art, in the style of Minecraft's own items: each icon is drawn
 * here as a grid of base colours, and the generator adds what makes it read like a Minecraft item: a dark
 * outline around the shape and a lit top-left / shaded bottom-right edge.
 *
 * Mod icons are full colour. Interface icons (ui_*) and waypoint icons (wp_*) are white with grey shading,
 * so the menus can tint them.
 *
 * Run from the project folder:
 *   java tools/PixelIconGenerator.java src/main/resources/assets/orbitclient/textures/gui/pixel
 * Writes NAME.png (16x16) for each icon and tools/_pixel_preview.png (every icon at x4, on the menu colour).
 */
public class PixelIconGenerator {
	static final int S = 16;
	static final Map<Character, Integer> PALETTE = new LinkedHashMap<>();

	static {
		PALETTE.put('w', 0xF2F2F2); // white
		PALETTE.put('x', 0xB5B5B5); // light grey / iron
		PALETTE.put('s', 0x7C7C7C); // stone grey
		PALETTE.put('k', 0x3C3C3C); // dark grey
		PALETTE.put('q', 0x1E1E1E); // near black (details)
		PALETTE.put('y', 0xF7C932); // gold
		PALETTE.put('o', 0xE8862A); // orange / copper
		PALETTE.put('r', 0xDA3B3B); // red
		PALETTE.put('p', 0xF07BB4); // pink
		PALETTE.put('m', 0xA45AE0); // purple
		PALETTE.put('b', 0x3E86E6); // blue
		PALETTE.put('c', 0x4FE0CF); // diamond
		PALETTE.put('g', 0x5BBF45); // green
		PALETTE.put('l', 0x9AE35A); // lime
		PALETTE.put('n', 0xA87443); // wood
		PALETTE.put('h', 0x5F3C1F); // dark wood
		PALETTE.put('f', 0xE9B78F); // skin
		PALETTE.put('z', 0xC9ECFF); // glass
		PALETTE.put('t', 0x2F9C88); // ender pearl
		PALETTE.put('T', 0x7BE6CB); // ender pearl light
		PALETTE.put('u', 0x2A4E9E); // dark blue
	}

	public static void main(String[] args) throws Exception {
		File out = new File(args.length > 0 ? args[0] : "pixel");
		out.mkdirs();
		Map<String, String[]> icons = icons();
		Map<String, BufferedImage> made = new LinkedHashMap<>();
		for (Map.Entry<String, String[]> e : icons.entrySet()) {
			boolean mono = e.getKey().startsWith("ui_") || e.getKey().startsWith("wp_");
			BufferedImage img = render(e.getKey(), e.getValue(), mono);
			ImageIO.write(img, "png", new File(out, e.getKey() + ".png"));
			made.put(e.getKey(), img);
		}
		preview(made, new File("tools/_pixel_preview.png"));
		System.out.println("Wrote " + made.size() + " pixel icons to " + out);
	}

	/** Places the drawing in the middle of a 16x16 image, then outlines and shades it. */
	static BufferedImage render(String name, String[] rows, boolean mono) {
		int h = rows.length, w = rows[0].length();
		for (String row : rows) if (row.length() != w) throw new IllegalStateException(name + ": rows differ in width: " + String.join("|", rows));
		int room = mono ? S : S - 2;
		if (w > room || h > room) throw new IllegalStateException(name + ": " + w + "x" + h + " is too big (max " + room + ")");
		int ox = (S - w) / 2, oy = (S - h) / 2;
		int[][] base = new int[S][S];
		boolean[][] filled = new boolean[S][S];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				char ch = rows[y].charAt(x);
				if (ch == '.') continue;
				Integer c = PALETTE.get(ch);
				if (c == null) throw new IllegalStateException(name + ": unknown colour '" + ch + "'");
				base[oy + y][ox + x] = mono ? 0xFFFFFF : c;
				filled[oy + y][ox + x] = true;
			}
		}
		BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
		for (int y = 0; y < S; y++) {
			for (int x = 0; x < S; x++) {
				if (filled[y][x]) {
					boolean litEdge = !at(filled, x, y - 1) || !at(filled, x - 1, y);
					boolean shadeEdge = !at(filled, x, y + 1) || !at(filled, x + 1, y);
					int c = base[y][x];
					if (mono) {
						if (shadeEdge && !litEdge) c = 0xC4C4C4;
					} else if (litEdge && !shadeEdge) {
						c = mix(c, 0xFFFFFF, 0.25f);
					} else if (shadeEdge && !litEdge) {
						c = mix(c, 0x000000, 0.22f);
					}
					img.setRGB(x, y, 0xFF000000 | c);
				} else if (!mono) {
					// The outline: the darkest neighbour's colour, much darker, like Minecraft's item edges.
					int darkest = -1;
					float best = Float.MAX_VALUE;
					int[][] nbs = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
					for (int[] d : nbs) {
						if (!at(filled, x + d[0], y + d[1])) continue;
						int c = base[y + d[1]][x + d[0]];
						float l = luma(c);
						if (l < best) {
							best = l;
							darkest = c;
						}
					}
					if (darkest >= 0) img.setRGB(x, y, 0xFF000000 | mix(darkest, 0x0B0B10, 0.68f));
				}
			}
		}
		return img;
	}

	static boolean at(boolean[][] f, int x, int y) {
		return x >= 0 && y >= 0 && x < S && y < S && f[y][x];
	}

	static float luma(int c) {
		return ((c >> 16) & 255) * 0.3f + ((c >> 8) & 255) * 0.59f + (c & 255) * 0.11f;
	}

	static int mix(int a, int b, float t) {
		int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
		return (r << 16) | (g << 8) | bl;
	}

	static void preview(Map<String, BufferedImage> icons, File file) throws Exception {
		int cols = 8, cell = 120, scale = 4;
		int rows = (icons.size() + cols - 1) / cols;
		BufferedImage sheet = new BufferedImage(cols * cell, rows * cell, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = sheet.createGraphics();
		g.setColor(new Color(0x151821));
		g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
		int i = 0;
		for (Map.Entry<String, BufferedImage> e : icons.entrySet()) {
			int x = (i % cols) * cell, y = (i / cols) * cell;
			g.drawImage(e.getValue(), x + (cell - S * scale) / 2, y + 12, S * scale, S * scale, null);
			g.drawImage(e.getValue(), x + cell - 22, y + 6, null);
			g.setColor(new Color(0xA8AFC0));
			g.drawString(e.getKey(), x + 6, y + cell - 10);
			i++;
		}
		g.dispose();
		ImageIO.write(sheet, "png", file);
	}

	static String[] a(String... rows) {
		return rows;
	}

	static Map<String, String[]> icons() {
		Map<String, String[]> m = new LinkedHashMap<>();
		// ---------------------------------------------------------------- HUD mods
		m.put("armor_status", a(
			"ccc......ccc",
			"cccc....cccc",
			"ccccc..ccccc",
			"cccccccccccc",
			"cccccccccccc",
			".cccccccccc.",
			"..cccccccc..",
			"..cccccccc..",
			"..cccccccc..",
			"..cccccccc..",
			"..cccccccc.."));
		m.put("clock", a(
			"....yyyy....",
			"..yywwwwyy..",
			".ywwwwqwwwy.",
			".ywwwwqwwwy.",
			"ywwwwwqwwwwy",
			"ywwwwwqqqwwy",
			"ywwwwwwwwwwy",
			"ywwwwwwwwwwy",
			".ywwwwwwwwy.",
			".ywwwwwwwwy.",
			"..yywwwwyy..",
			"....yyyy...."));
		m.put("combo_counter", a(
			"r.r.......xx",
			".r.......xwx",
			"r.r.....xwx.",
			".......xwx..",
			"......xwx...",
			".....xwx....",
			"..n.xwx.....",
			"...nwx......",
			"...hnn......",
			"..h.........",
			".h..........",
			"y..........."));
		m.put("cooldowns", a(
			"...tttt...",
			".tttTTttt.",
			".ttTTTTtt.",
			"ttTTwwTTtt",
			"ttTTwwTTtt",
			"tttTTTTttt",
			".tttTTttt.",
			".tttttttt.",
			"...tttt..."));
		m.put("coordinates", a(
			"...ssss...",
			".sswwwwss.",
			".swwwwwrs.",
			"swwwwwrrws",
			"swwwwrrwws",
			"swwwxxwwws",
			"swwxxwwwws",
			".swxwwwws.",
			".sswwwwss.",
			"...ssss..."));
		m.put("cps", a(
			"....s....",
			".rrrswww.",
			"rrrrswwww",
			"rrrrswwww",
			"rrrrswwww",
			"sssssssss",
			"wwwwwwwww",
			"wwwwwwwww",
			"wwwwwwwww",
			".wwwwwww.",
			"..wwwww.."));
		m.put("day_counter", a(
			".....y.....",
			".y...y...y.",
			"..y.....y..",
			"....yyy....",
			"...yyyyy...",
			"yy.yyoyy.yy",
			"...yyyyy...",
			"....yyy....",
			"..y.....y..",
			".y...y...y.",
			".....y....."));
		m.put("direction_hud", a(
			".....r.....",
			"....rrr....",
			"...rrrrr...",
			"..rrrrrrr..",
			".rrrrrrrrr.",
			"....xxx....",
			"....xxx....",
			"....xxx....",
			"....xxx...."));
		m.put("fps", a(
			"s.......llll",
			"s........lll",
			"s.......l.ll",
			"s......l...l",
			"s.l...l.....",
			"s.ll.l......",
			"sl..l.......",
			"s...........",
			"ssssssssssss"));
		m.put("item_counter", a(
			"hhhhhhhhhhhh",
			"hnnnnnnnnnnh",
			"hnnnnnnnnnnh",
			"hnnnnnnnnnnh",
			"hhhhhxxhhhhh",
			"hnnnnxxnnnnh",
			"hnnnnnnnnnnh",
			"hnnnnnnnnnnh",
			"hnnnnnnnnnnh",
			"hhhhhhhhhhhh"));
		m.put("item_tracker", a(
			"ssssssssss",
			"sxxxxxxxxs",
			"ssssssssss",
			".ssxxxxss.",
			"..ssxxss..",
			"...ssss...",
			"....ss...."));
		m.put("key_strokes", a(
			"....xxx....",
			"....xqx....",
			"....xxx....",
			"...........",
			"xxx.xxx.xxx",
			"xqx.xqx.xqx",
			"xxx.xxx.xxx"));
		m.put("memory_usage", a(
			"gggggggggggg",
			"gkkgkkgkkggg",
			"gkkgkkgkkggg",
			"gggggggggggg",
			"y.y.y.y.y.y."));
		m.put("pack_display", a(
			"nnnnnnnnnn",
			"nbbbbbbbbn",
			"nbbbbbbybn",
			"nbbbbbbbbn",
			"nbbgbbbbbn",
			"nbgggbbgbn",
			"nggggggggn",
			"nnnnnnnnnn"));
		m.put("playtime", a(
			"...gggg...",
			".gggggggg.",
			".ggwwgggg.",
			"gggwwwgggg",
			"gggwwwwggg",
			"gggwwwgggg",
			".ggwwgggg.",
			".gggggggg.",
			"...gggg..."));
		m.put("potion_counter", a(
			"...nn...",
			"...zz...",
			"..zzzz..",
			".zrrrrz.",
			"zrrwrrrz",
			"zrrrrrrz",
			"zrrrrrrz",
			".zrrrrz.",
			"..zzzz.."));
		m.put("potion_effects", a(
			"...nn..w",
			"...zz...",
			"..zzzz..",
			".zbbbbz.",
			"zbbwbbbz",
			"zbbbbbbz",
			"zbbbbbbz",
			".zbbbbz.",
			"..zzzz.."));
		m.put("reach_display", a(
			".......kkk",
			"........kk",
			".......n.k",
			"......n...",
			".....n....",
			"....n.....",
			"...n......",
			"w.n.......",
			".ww.......",
			"ww.w......"));
		m.put("saturation", a(
			".....oooo.",
			"....oooooo",
			"...ooooooo",
			"...oooooo.",
			"..wooooo..",
			".w.ooo....",
			"ww........",
			"w........."));
		m.put("speedometer", a(
			"....yyy",
			"...yyy.",
			"..yyy..",
			".yyyyyy",
			"...yyy.",
			"..yyy..",
			".yy....",
			"y......"));
		m.put("stopwatch", a(
			"....kk....",
			"...xxxx...",
			".xxwwwwxx.",
			"xwwwwqwwwx",
			"xwwwwqwwwx",
			"xwwwwqqwwx",
			"xwwwwwwwwx",
			".xxwwwwxx.",
			"...xxxx..."));
		m.put("waila", a(
			"mmmmmmmmmmmm",
			"mqqqqqqqqqqm",
			"mqwwwwwwqqqm",
			"mqqqqqqqqqqm",
			"mqssssqqqqqm",
			"mqqqqqqqqqqm",
			"mmmmmmmmmmmm"));
		// ---------------------------------------------------------------- server mods
		m.put("auto_text_hotkey", a(
			".sssssssss.",
			"swwwwwwwwws",
			"swwqqqqqwws",
			"swwwwqwwwws",
			"swwwwqwwwws",
			"swwwwqwwwws",
			"swwwwqwwwws",
			"swwwwwwwwws",
			"sxxxxxxxxxs",
			".sssssssss."));
		m.put("boss_bar", a(
			"..kkkkkkkk..",
			".kkkkkkkkkk.",
			".kwwkkkkwwk.",
			".kkkkkkkkkk.",
			"..kkwkkwkk..",
			"...kkkkkk...",
			"............",
			"kkkkkkkkkkkk",
			"kmmmmmmmsssk",
			"kkkkkkkkkkkk"));
		m.put("chat", a(
			".wwwwwwwwww.",
			"wwwwwwwwwwww",
			"wwssssssssww",
			"wwwwwwwwwwww",
			"wwsssssswwww",
			"wwwwwwwwwwww",
			".wwwwwwwwww.",
			"..ww........",
			".w.........."));
		m.put("ping", a(
			".........gg",
			".........gg",
			"......gg.gg",
			"......gg.gg",
			"...gg.gg.gg",
			"...gg.gg.gg",
			"gg.gg.gg.gg",
			"gg.gg.gg.gg"));
		m.put("scoreboard", a(
			"xxxxxxxxxx",
			"xwwwwwwwwx",
			"xwrrwwbbwx",
			"xwwwwwwwwx",
			"xwqqwwqqwx",
			"xwwwwwwwwx",
			"xwqqwwqqwx",
			"xwwwwwwwwx",
			"xxxxxxxxxx"));
		m.put("server_address", a(
			"ssssssssss",
			"skkkkkkgks",
			"ssssssssss",
			"skkkkkkgks",
			"ssssssssss",
			"skkkkkkrks",
			"ssssssssss"));
		m.put("waypoints", a(
			"..rrrr..",
			".rrrrrr.",
			"rrrwwrrr",
			"rrrwwrrr",
			".rrrrrr.",
			"..rrrr..",
			"...rr...",
			"...rr..."));
		// ---------------------------------------------------------------- mechanic mods
		m.put("block_outline", a(
			"ww........ww",
			"w..........w",
			"..gggggggg..",
			"..gngggngg..",
			"..nnnnnnnn..",
			"..nhnnnnhn..",
			"..nnnnhnnn..",
			"..nnhnnnnn..",
			"w..........w",
			"ww........ww"));
		m.put("borderless_fullscreen", a(
			"ssssssssssss",
			"sbbbbbbbbbbs",
			"sbwwbbbbwwbs",
			"sbwbbbbbbwbs",
			"sbbbbbbbbbbs",
			"sbwbbbbbbwbs",
			"sbwwbbbbwwbs",
			"sbbbbbbbbbbs",
			"ssssssssssss",
			".....ss.....",
			"...ssssss..."));
		m.put("cape_physics", a(
			"yyyyyyyyy...",
			"rrrrrrrrr...",
			"rrrrrrrrrr..",
			".rrrrrrrrrr.",
			"..rrrrrrrrrr",
			"..rrrrrrrrrr",
			".rrrrrrrrrr.",
			"rrrrrrrrrr..",
			"rrrrrrrrr...",
			"rr.rrrr.rr.."));
		m.put("crosshair", a(
			".....r.....",
			"...rrrrr...",
			"..r..r..r..",
			".r...r...r.",
			".r.......r.",
			"rrrr.w.rrrr",
			".r.......r.",
			".r...r...r.",
			"..r..r..r..",
			"...rrrrr...",
			".....r....."));
		m.put("displacement", a(
			".....w.....",
			"....www....",
			".....w.....",
			".w...w...w.",
			"wwwwwwwwwww",
			".w...w...w.",
			".....w.....",
			"....www....",
			".....w....."));
		m.put("fov_changer", a(
			".........y",
			".......wwy",
			".....ww..y",
			"...ww....y",
			"bww......y",
			"...ww....y",
			".....ww..y",
			".......wwy",
			".........y"));
		m.put("freelook", a(
			"...wwwww...",
			".ww.....ww.",
			"w...bbb...w",
			"w..bbqbb..w",
			"w...bbb...w",
			".ww.....ww.",
			"...wwwww..."));
		m.put("fullbright", a(
			".yy.",
			"yooy",
			".oo.",
			".nn.",
			".nn.",
			".nn.",
			".nn.",
			".hh.",
			".hh."));
		m.put("glint_colorizer", a(
			".....m.....",
			".....m.....",
			"....mpm....",
			"...mpppm...",
			"mmmppwppmmm",
			"...mpppm...",
			"....mpm....",
			".....m.....",
			".....m....."));
		m.put("hit_color", a(
			"ggggrrrr",
			"ggggrrrr",
			"gqqgrqqr",
			"ggggrrrr",
			"gghhhhrr",
			"ggggrrrr",
			"ggggrrrr",
			"ggggrrrr"));
		m.put("hurt_cam", a(
			".rrr.rrr.",
			"rwwrrrrrr",
			"rwrrrrrrr",
			"rrrrrrrrr",
			"rrrrrrrrr",
			".rrrrrrr.",
			"..rrrrr..",
			"...rrr...",
			"....r...."));
		m.put("item_physics", a(
			"..cccc..",
			".cwcccc.",
			"cwcccccc",
			".cccccc.",
			"..cccc..",
			"...cc...",
			"........",
			"..kkkk.."));
		m.put("low_fire", a(
			"....r....",
			"...rr....",
			"...ror..r",
			"..rooor.r",
			".rooyoorr",
			".royyyor.",
			"..ryyyr..",
			"ssssssss."));
		m.put("menu_blur", a(
			"xxxxxxxxxx",
			"xzzzzzzzzx",
			"xzwzzzzzzx",
			"xzzwzzzzzx",
			"xzzzzzzzzx",
			"xzzzzzwzzx",
			"xzzzzzzwzx",
			"xzzzzzzzzx",
			"xxxxxxxxxx"));
		m.put("motion_blur", a(
			"........bb..",
			"xx.....bbbb.",
			"...xx.bbbbbb",
			"xx.....bbbb.",
			"........bb.."));
		m.put("nametags", a(
			"......k...",
			".....k....",
			"..nnnnnn..",
			".nnwwwwnn.",
			"nnnnnnnnnn",
			"nnnwwwnnnn",
			"nnnnnnnnnn",
			".nnnnnnnn."));
		m.put("nick_hider", a(
			"hhhhhhhh",
			"hhhhhhhh",
			"hffffffh",
			"qqqqqqqq",
			"ffffffff",
			"ffhhhhff",
			"ffffffff",
			"ffffffff"));
		m.put("particle_changer", a(
			"rr....bb..",
			"rr....bb..",
			"...yy.....",
			"...yy...gg",
			"........gg",
			"pp...cc...",
			"pp...cc..."));
		m.put("particle_multiplier", a(
			"..w.......",
			".www....w.",
			"..w....www",
			"........w.",
			"....w.....",
			"...www....",
			"..wwwww...",
			"...www....",
			"....w....."));
		m.put("screenshot", a(
			"...kkk......",
			"kkkkkkkkkkkk",
			"kxxxxxxxxxxk",
			"kxxxkkkkxxxk",
			"kxxkbbbbkxxk",
			"kxxkbwbbkxxk",
			"kxxkbbbbkxxk",
			"kxxxkkkkxxxk",
			"kkkkkkkkkkkk"));
		m.put("shiny_pots", a(
			"w..nn...",
			"...zz..w",
			"..zzzz..",
			".zppppz.",
			"zppwpppz",
			"zppppppz",
			"zppppppz",
			".zppppz.",
			"..zzzz.w"));
		m.put("snaplook", a(
			"...bbbb.b..",
			".bb....bbb.",
			"b.....bbbbb",
			"b..........",
			"b.........b",
			"b.........b",
			".b.......b.",
			"..bb...bb..",
			"....bbb...."));
		m.put("sound_changer", a(
			"...mmmmm",
			"...mmmmm",
			"...m...m",
			"...m...m",
			"...m...m",
			".mmm.mmm",
			"mmmmmmmm",
			".mm..mm."));
		m.put("team_view", a(
			"hhhh..hhhh",
			"ffff..ffff",
			"qffq..qffq",
			"ffff..ffff",
			"bbbb..rrrr",
			"bbbb..rrrr",
			"bbbb..rrrr"));
		m.put("time_changer", a(
			"..wwww....",
			".wwww.....",
			"wwww......",
			"wwww......",
			"wwww......",
			"wwwww....w",
			".wwwwwwww.",
			"..wwwwww.."));
		m.put("toggle_sneak_sprint", a(
			".....ff...",
			".....ff...",
			"...bbbb...",
			"..b.bbb.f.",
			".....bb...",
			"....u.u...",
			"...u...u..",
			"..u.....u."));
		m.put("weather_changer", a(
			"...wwww...",
			".wwwwwwww.",
			"wwwwwwwwww",
			".wwwwwwww.",
			".b..b..b..",
			"b..b..b..."));
		m.put("zoom", a(
			"........zz.",
			".......zzzz",
			"......oozz.",
			".....oooo..",
			"....oooo...",
			"...oooo....",
			"..oooo.....",
			".oooo......",
			"ooo........",
			".o........."));
		// ---------------------------------------------------------------- interface (tinted by the menus)
		m.put("ui_close", a(
			"ww......ww",
			"www....www",
			".www..www.",
			"..wwwwww..",
			"...wwww...",
			"...wwww...",
			"..wwwwww..",
			".www..www.",
			"www....www",
			"ww......ww"));
		m.put("ui_edit", a(
			"........ww",
			".......www",
			"......www.",
			".....www..",
			"....www...",
			"...www....",
			"..www.....",
			".www......",
			"ww........",
			"w........."));
		m.put("ui_hud", a(
			"wwwwwwwwwwww",
			"w..........w",
			"w.ww.......w",
			"w..........w",
			"w......www.w",
			"w......www.w",
			"w..........w",
			"wwwwwwwwwwww"));
		m.put("ui_import", a(
			"....ww....",
			"....ww....",
			"....ww....",
			".wwwwwwww.",
			"..wwwwww..",
			"...wwww...",
			"....ww....",
			"w........w",
			"wwwwwwwwww"));
		m.put("ui_share", a(
			"....ww....",
			"...wwww...",
			"..wwwwww..",
			".wwwwwwww.",
			"....ww....",
			"....ww....",
			"....ww....",
			"w........w",
			"wwwwwwwwww"));
		m.put("ui_mods", a(
			"...wwww...",
			".ww....ww.",
			".w......w.",
			"w...ww...w",
			"w..wwww..w",
			"w..wwww..w",
			"w...ww...w",
			".w......w.",
			".ww....ww.",
			"...wwww..."));
		m.put("ui_power", a(
			"....ww....",
			".w..ww..w.",
			"w...ww...w",
			"w...ww...w",
			"w........w",
			"w........w",
			".w......w.",
			"..wwwwww.."));
		m.put("ui_profiles", a(
			"..ww....ww..",
			".wwww..wwww.",
			".wwww..wwww.",
			"..ww....ww..",
			"............",
			".wwww..wwww.",
			"wwwwwwwwwwww",
			"wwwwwwwwwwww"));
		m.put("ui_reset", a(
			"...wwww.w..",
			".ww....www.",
			"w.....wwwww",
			"w..........",
			"w.........w",
			"w.........w",
			".w.......w.",
			"..ww...ww..",
			"....www...."));
		m.put("ui_search", a(
			"..wwww....",
			".w....w...",
			"w......w..",
			"w......w..",
			"w......w..",
			".w....w...",
			"..wwwwww..",
			"......www.",
			".......www",
			"........ww"));
		m.put("ui_settings", a(
			"...w..w...",
			"..wwwwww..",
			".wwwwwwww.",
			"wwww..wwww",
			".ww....ww.",
			".ww....ww.",
			"wwww..wwww",
			".wwwwwwww.",
			"..wwwwww..",
			"...w..w..."));
		m.put("ui_star", a(
			"....ww....",
			"....ww....",
			"...wwww...",
			"wwwwwwwwww",
			".wwwwwwww.",
			"..wwwwww..",
			"..wwwwww..",
			".www..www.",
			".ww....ww."));
		m.put("ui_star_outline", a(
			"....ww....",
			"....ww....",
			"...w..w...",
			"www....www",
			".w......w.",
			"..w....w..",
			"..w....w..",
			".w..ww..w.",
			".ww....ww."));
		m.put("ui_trash", a(
			"...wwww...",
			"wwwwwwwwww",
			".w......w.",
			".w.w..w.w.",
			".w.w..w.w.",
			".w.w..w.w.",
			".w......w.",
			"..wwwwww.."));
		m.put("ui_wardrobe", a(
			"www......www",
			"wwww....wwww",
			"wwwww..wwwww",
			"wwwwwwwwwwww",
			"wwwwwwwwwwww",
			".wwwwwwwwww.",
			"..wwwwwwww..",
			"..wwwwwwww..",
			"..wwwwwwww..",
			"..wwwwwwww.."));
		// ---------------------------------------------------------------- waypoints (tinted by their colour)
		m.put("wp_arrow", a(
			"ww....",
			"wwww..",
			"wwwwww",
			"wwww..",
			"ww...."));
		m.put("wp_pin", a(
			"..wwww..",
			".wwwwww.",
			"www..www",
			"www..www",
			".wwwwww.",
			"..wwww..",
			"...ww...",
			"...ww..."));
		m.put("wp_home", a(
			"....ww....",
			"...wwww...",
			"..wwwwww..",
			".wwwwwwww.",
			"wwwwwwwwww",
			".www..www.",
			".www..www.",
			".wwwwwwww."));
		m.put("wp_flag", a(
			"wwwwwww.",
			"wwwwwwww",
			"wwwwwww.",
			"w.......",
			"w.......",
			"w.......",
			"w......."));
		m.put("wp_diamond", a(
			"..wwww..",
			".wwwwww.",
			"wwwwwwww",
			".wwwwww.",
			"..wwww..",
			"...ww..."));
		m.put("wp_skull", a(
			".wwwwww.",
			"wwwwwwww",
			"w..ww..w",
			"w..ww..w",
			"wwwwwwww",
			".wwwwww.",
			".w.ww.w."));
		m.put("wp_sword", a(
			".......ww",
			"......www",
			".....www.",
			"....www..",
			".w.www...",
			"..www....",
			"..ww.....",
			".w..w....",
			"w........"));
		return m;
	}
}
