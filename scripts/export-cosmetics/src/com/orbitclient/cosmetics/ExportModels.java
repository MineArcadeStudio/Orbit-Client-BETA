package com.orbitclient.cosmetics;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.joml.Matrix4f;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;

/**
 * Exports every cosmetic for Orbit Launcher's 3D player preview: each voxel model once (grid, size,
 * origin, palette) and, per cosmetic, the models it draws and where, frame by frame, by running the
 * cosmetic's own renderer against a recording collector. Capes go in as their texture frames.
 *
 * <p>File (deflated, big-endian): "OCM1", models, cosmetics, capes. See Orbit Launcher's
 * native/src/wardrobe/data.rs for the reader.
 */
final class ExportModels {
	static final int FPS = 30;
	static final double SECONDS = 6;

	private record Draw(VoxelModel model, int tint, float[] m) {
	}

	private ExportModels() {
	}

	static void write(File out, File capes) throws Exception {
		PlayerModel model = new PlayerModel(LayerDefinition.create(PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64).bakeRoot(), false);
		Map<VoxelModel, Integer> models = new IdentityHashMap<>();
		List<VoxelModel> modelList = new ArrayList<>();
		ByteArrayOutputStream cosBytes = new ByteArrayOutputStream();
		DataOutputStream cos = new DataOutputStream(cosBytes);
		List<Cosmetic> all = Cosmetics.all();
		cos.writeShort(all.size());
		for (Cosmetic c : all) {
			str(cos, c.id);
			str(cos, c.name);
			cos.writeByte(c.slot.ordinal());
			cos.writeInt(c.defaultColor);
			cos.writeByte(c.colorable ? 1 : 0);
			cos.writeByte(c.adventDay);
			cos.writeByte(c.slot == CosmeticSlot.CAPE ? c.capeFrames : 0);
			if (c.renderer == null) {
				cos.writeShort(0);
				continue;
			}
			int frames = c.animated ? (int) (FPS * SECONDS) : 1;
			cos.writeShort(frames);
			for (int f = 0; f < frames; f++) {
				double time = f / (double) FPS;
				List<Draw> rest = run(c, model, time, 0);
				List<Draw> turned = run(c, model, time, 0.6f);
				cos.writeShort(rest.size());
				for (int i = 0; i < rest.size(); i++) {
					Draw d = rest.get(i);
					Integer index = models.get(d.model);
					if (index == null) {
						index = modelList.size();
						models.put(d.model, index);
						modelList.add(d.model);
					}
					boolean onHead = i < turned.size() && !same(d.m, turned.get(i).m);
					cos.writeShort(index);
					cos.writeByte(onHead ? 1 : 0);
					cos.writeInt(d.tint);
					for (float v : d.m) cos.writeFloat(v);
				}
			}
		}

		ByteArrayOutputStream all2 = new ByteArrayOutputStream();
		DataOutputStream o = new DataOutputStream(all2);
		o.write("OCM1".getBytes(StandardCharsets.US_ASCII));
		o.writeShort(modelList.size());
		for (VoxelModel m : modelList) writeModel(o, m);
		o.write(cosBytes.toByteArray());
		// Capes: every frame's texture as PNG (256x128, vanilla cape layout at 4x).
		List<File> capeFiles = new ArrayList<>();
		for (Cosmetic c : all) {
			if (c.slot != CosmeticSlot.CAPE) continue;
			for (int f = 0; f < Math.max(1, c.capeFrames); f++) capeFiles.add(new File(capes, c.id + "_" + f + ".png"));
		}
		o.writeShort(capeFiles.size());
		for (File f : capeFiles) {
			BufferedImage img = ImageIO.read(f);
			// Only the cape's own part of the texture (22x17 of the 64x32 layout).
			int s = img.getWidth() / 64;
			BufferedImage crop = img.getSubimage(0, 0, 22 * s, 17 * s);
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			ImageIO.write(crop, "png", png);
			str(o, f.getName().replace(".png", ""));
			o.writeInt(png.size());
			o.write(png.toByteArray());
		}
		o.flush();
		try (DeflaterOutputStream z = new DeflaterOutputStream(new FileOutputStream(out))) {
			z.write(all2.toByteArray());
		}
		System.out.println("Wrote " + modelList.size() + " models, " + all.size() + " cosmetics and " + capeFiles.size() + " cape frames to " + out);
	}

	private static boolean same(float[] a, float[] b) {
		for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - b[i]) > 1e-4f) return false;
		return true;
	}

	/** Runs the cosmetic's renderer once at {@code time} and records what it draws. */
	@SuppressWarnings("unchecked")
	private static List<Draw> run(Cosmetic c, PlayerModel model, double time, float headYaw) throws Exception {
		// The pet's smoothing remembers positions between draws (and then asks the game for its screen).
		for (String name : new String[]{"PET_POS", "PET_TIME"}) {
			Field f = CosmeticManager.class.getDeclaredField(name);
			f.setAccessible(true);
			((Map<?, ?>) f.get(null)).clear();
		}
		model.head.yRot = headYaw;
		List<Draw> draws = new ArrayList<>();
		SubmitNodeCollector collector = (SubmitNodeCollector) Proxy.newProxyInstance(ExportModels.class.getClassLoader(),
			new Class<?>[]{SubmitNodeCollector.class}, (proxy, method, args) -> {
				if (method.getName().equals("submitCustomGeometry")) {
					PoseStack pose = (PoseStack) args[0];
					Object renderer = args[2];
					VoxelModel voxels = null;
					Integer tint = null;
					for (Field f : renderer.getClass().getDeclaredFields()) {
						f.setAccessible(true);
						Object v = f.get(renderer);
						if (v instanceof VoxelModel vm) voxels = vm;
						else if (f.getType() == int.class) tint = (Integer) v;
					}
					if (voxels == null || tint == null) throw new IllegalStateException("Unexpected draw in " + c.id);
					Matrix4f m = new Matrix4f(pose.last().pose());
					draws.add(new Draw(voxels, tint, new float[]{
						m.m00(), m.m01(), m.m02(), m.m10(), m.m11(), m.m12(), m.m20(), m.m21(), m.m22(), m.m30(), m.m31(), m.m32()}));
				}
				return method.getReturnType() == boolean.class ? false : null;
			});
		// Made without its constructor (that needs the game bootstrapped for item stacks): every field 0.
		Field unsafeF = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		unsafeF.setAccessible(true);
		AvatarRenderState state = (AvatarRenderState) ((sun.misc.Unsafe) unsafeF.get(null)).allocateInstance(AvatarRenderState.class);
		PoseStack pose = new PoseStack();
		c.renderer.render(new Cosmetic.Context(pose, collector, 0xF000F0, model, state, c.defaultColor, time, 0f));
		model.head.yRot = 0;
		return draws;
	}

	private static void writeModel(DataOutputStream o, VoxelModel m) throws Exception {
		Field gridF = VoxelModel.class.getDeclaredField("grid");
		Field palF = VoxelModel.class.getDeclaredField("gridPalette");
		Field pointsF = VoxelModel.class.getDeclaredField("points");
		Field countF = VoxelModel.class.getDeclaredField("pointCount");
		gridF.setAccessible(true);
		palF.setAccessible(true);
		pointsF.setAccessible(true);
		countF.setAccessible(true);
		char[][][] grid = (char[][][]) gridF.get(m);
		@SuppressWarnings("unchecked")
		Map<Character, VoxelModel.Paint> palette = (Map<Character, VoxelModel.Paint>) palF.get(m);
		float[] points = (float[]) pointsF.get(m);
		int count = countF.getInt(m);
		int ny = grid.length, nz = grid[0].length, nx = grid[0][0].length;
		// Voxel size and origin from the corner points: min corner, and the step between grid lines.
		float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
		for (int i = 0; i < count; i++) {
			minX = Math.min(minX, points[i * 3]);
			maxX = Math.max(maxX, points[i * 3]);
			minY = Math.min(minY, points[i * 3 + 1]);
			minZ = Math.min(minZ, points[i * 3 + 2]);
		}
		int x0 = nx, x1 = -1, y0 = ny, z0 = nz;
		for (int y = 0; y < ny; y++) for (int z = 0; z < nz; z++) for (int x = 0; x < nx; x++) {
			if (grid[y][z][x] == '.') continue;
			x0 = Math.min(x0, x);
			x1 = Math.max(x1, x);
			y0 = Math.min(y0, y);
			z0 = Math.min(z0, z);
		}
		float size = x1 >= x0 ? (maxX - minX) / (x1 - x0 + 1) : 1;
		o.writeShort(nx);
		o.writeShort(ny);
		o.writeShort(nz);
		o.writeFloat(size);
		o.writeFloat(minX - x0 * size);
		o.writeFloat(minY - y0 * size);
		o.writeFloat(minZ - z0 * size);
		List<Character> keys = new ArrayList<>(palette.keySet());
		o.writeByte(keys.size());
		for (char k : keys) {
			VoxelModel.Paint p = palette.get(k);
			o.writeInt(p.argb());
			o.writeByte(p.tinted() ? 1 : 0);
			o.writeFloat(p.shade());
			o.writeByte(p.glow() ? 1 : 0);
		}
		for (int y = 0; y < ny; y++) for (int z = 0; z < nz; z++) for (int x = 0; x < nx; x++) {
			char ch = grid[y][z][x];
			o.writeByte(ch == '.' ? 0 : keys.indexOf(ch) + 1);
		}
	}

	private static void str(DataOutputStream o, String s) throws IOException {
		byte[] b = s.getBytes(StandardCharsets.UTF_8);
		o.writeShort(b.length);
		o.write(b);
	}
}
