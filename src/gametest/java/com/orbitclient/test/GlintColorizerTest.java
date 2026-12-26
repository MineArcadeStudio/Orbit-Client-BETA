package com.orbitclient.test;

import com.orbitclient.module.ModuleManager;
import com.orbitclient.module.visual.GlintColorizerModule;
import com.orbitclient.setting.ColorSetting;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
//? if >=26.4 {
/*import net.minecraft.client.renderer.texture.TextureHandle;
*///?} else
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/**
 * Glint Colorizer with a chroma color: the tinted glint is made once and recolored in place (not a new
 * texture every tick), and turning the mod off gives the glint back to Minecraft.
 */
@SuppressWarnings("UnstableApiUsage")
public class GlintColorizerTest implements FabricClientGameTest {
	private static final Identifier GLINT = Identifier.withDefaultNamespace("textures/misc/enchanted_glint_item.png");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (Boolean.getBoolean("orbit.chatTest")) return;  // an EncryptedChatTest run (-PchatTest)
		if (Boolean.getBoolean("orbit.partyShots")) return;  // a Party Chat screenshots run (-PpartyShots)
		if (Boolean.getBoolean("orbit.perfTest")) return;  // a PerformanceTest run
		if (Boolean.getBoolean("orbit.freelookTest")) return;  // a FreelookTest run (-PfreelookTest)
		if (Boolean.getBoolean("orbit.accountTest")) return;  // a SessionSwitchTest-only run (-PaccountTest)
		if (Boolean.getBoolean("orbit.shotsOnly")) return;  // a screenshots-only run (-PshotsOnly)
		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			sp.getClientWorld().waitForChunksRender();
			GlintColorizerModule glint = ModuleManager.get(GlintColorizerModule.class);
			//? if >=26.4
			/*TextureHandle vanilla = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));*/
			context.runOnClient(mc -> {
				glint.getSettings().stream().filter(s -> s instanceof ColorSetting).forEach(s -> ((ColorSetting) s).setChroma(true));
				glint.setEnabled(true);
			});
			context.waitTicks(3);
			//? if >=26.4 {
			/*// 26.4 hands out the GPU texture, not the provider: Orbit's is the one that replaced Minecraft's.
			TextureHandle first = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			context.waitTicks(40);
			TextureHandle later = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			if (first == vanilla) throw new AssertionError("The tinted glint isn't in place");
			*///?} else {
			AbstractTexture first = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			context.waitTicks(40);
			AbstractTexture later = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			if (!first.getClass().getSimpleName().equals("GlintTexture")) {
				throw new AssertionError("The tinted glint isn't in place: " + first.getClass());
			}
			//?}
			if (later != first) throw new AssertionError("A chroma glint made a new texture instead of recoloring its own");

			context.runOnClient(mc -> glint.setEnabled(false));
			context.waitTicks(3);
			//? if >=26.4 {
			/*TextureHandle back = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			if (back == first) throw new AssertionError("The tinted glint stayed after turning the mod off");
			*///?} else {
			AbstractTexture back = context.computeOnClient(mc -> mc.getTextureManager().getTexture(GLINT));
			if (back.getClass().getSimpleName().equals("GlintTexture")) throw new AssertionError("The tinted glint stayed after turning the mod off");
			//?}
			context.runOnClient(mc -> glint.getSettings().stream().filter(s -> s instanceof ColorSetting).forEach(s -> ((ColorSetting) s).setChroma(false)));
			System.out.println("[GLINT] Chroma glint recolored in place; Minecraft's glint is back after turning it off (" + back.getClass().getSimpleName() + ")");
		}
	}
}
