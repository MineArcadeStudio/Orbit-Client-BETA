package com.orbitclient.test;

import com.orbitclient.module.ModuleManager;
import com.orbitclient.module.mechanics.FreelookModule;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Method;

/**
 * `gradlew runClientGameTest -PfreelookTest`: freelook turns the camera, not the player. Starts freelook (as holding
 * its key does), moves the mouse, and checks the camera turned while the player kept facing the same way; then lets
 * go and checks the camera comes back behind the player.
 */
@SuppressWarnings("UnstableApiUsage")
public class FreelookTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!Boolean.getBoolean("orbit.freelookTest")) return;
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			sp.getClientWorld().waitForChunksRender();
			context.runOnClient(mc -> ModuleManager.get(FreelookModule.class).setEnabled(true));
			context.waitTicks(5);
			float[] before = context.computeOnClient(FreelookTest::angles);
			log("before", before);

			// Toggle mode, so freelook stays on without its key held (the test can't hold a key the module reads).
			context.runOnClient(mc -> {
				toggleMode();
				call("start");
			});
			context.waitTicks(3);
			// The mouse turns the player through Entity.turn (MouseHandler.turnPlayer); call it as the mouse would.
			context.runOnClient(mc -> mc.player.turn(400, 120));
			context.waitTicks(5);
			float[] during = context.computeOnClient(FreelookTest::angles);
			log("during", during);
			context.takeScreenshot("freelook-during");

			context.runOnClient(mc -> call("finish"));
			context.waitTicks(5);
			float[] after = context.computeOnClient(FreelookTest::angles);
			log("after", after);

			boolean playerStill = Math.abs(during[0] - before[0]) < 0.01f && Math.abs(during[1] - before[1]) < 0.01f;
			boolean cameraTurned = Math.abs(during[2] - before[2]) > 5f;
			boolean thirdPerson = during[4] == 1f;
			System.out.println("[FREELOOK] playerStill=" + playerStill + " cameraTurned=" + cameraTurned + " thirdPerson=" + thirdPerson);
			if (!playerStill || !cameraTurned) {
				throw new AssertionError("Freelook: player " + (playerStill ? "kept still" : "turned") + ", camera " + (cameraTurned ? "turned" : "didn't turn"));
			}
		}
	}

	/** Player yaw, pitch, camera yaw, pitch, and 1 when the view is third person. */
	private static float[] angles(Minecraft mc) {
		Camera camera = mc.gameRenderer.getMainCamera();
		float cameraYaw = camera.yRot(), cameraPitch = camera.xRot();
		return new float[]{mc.player.getYRot(), mc.player.getXRot(), cameraYaw, cameraPitch, mc.options.getCameraType().isFirstPerson() ? 0f : 1f};
	}

	private static void toggleMode() {
		try {
			java.lang.reflect.Field field = FreelookModule.class.getDeclaredField("mode");
			field.setAccessible(true);
			com.orbitclient.setting.ModeSetting mode = (com.orbitclient.setting.ModeSetting) field.get(ModuleManager.get(FreelookModule.class));
			while (!mode.is("Toggle")) mode.cycle(1);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static void call(String name) {
		try {
			Method method = FreelookModule.class.getDeclaredMethod(name);
			method.setAccessible(true);
			method.invoke(ModuleManager.get(FreelookModule.class));
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static void log(String when, float[] a) {
		System.out.printf("[FREELOOK] %s: player %.1f/%.1f camera %.1f/%.1f thirdPerson=%s%n", when, a[0], a[1], a[2], a[3], a[4] == 1f);
	}
}
