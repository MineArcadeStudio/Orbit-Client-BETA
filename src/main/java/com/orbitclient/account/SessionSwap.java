package com.orbitclient.account;

//? if >=1.20.3 {
import com.mojang.authlib.minecraft.UserApiService;
//? if >=26.3 {
/*import com.mojang.authlib.services.FriendsService;
import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import com.mojang.authlib.services.ProfileResult;
*///?} else {
import com.mojang.authlib.yggdrasil.ProfileResult;
import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService;
//?}
//? if >=26.2 <26.3
/*import com.mojang.authlib.yggdrasil.FriendsService;*/
//? if >=26.2
/*import net.minecraft.client.gui.screens.social.RemoteFriendListUpdateHandler;*/
import com.orbitclient.mixin.MinecraftAccountAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import net.minecraft.client.telemetry.ClientTelemetryManager;
import net.minecraft.server.Services;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Signs the running game in as another Microsoft account, without restarting it. Builds everything that
 * belongs to an account off the main thread (session services, profile and skin, chat signing keys,
 * social and reporting, and from 26.2 Mojang's friends list), then swaps it all into Minecraft at once on the
 * main thread, between frames. Only from the menus: a world or server keeps the account it joined with.
 * 26.3 reaches Mojang's services through authlib's discovery service instead of YggdrasilAuthenticationService.
 */
public final class SessionSwap {
	private SessionSwap() {
	}

	/** Completes on the main thread once the game uses the new account. The token must be a valid Minecraft access token. */
	public static CompletableFuture<Void> switchTo(String name, UUID uuid, String accessToken) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null || mc.getConnection() != null) {
			return CompletableFuture.failedFuture(new IllegalStateException("Leave the world before switching accounts"));
		}
		CompletableFuture<Void> done = new CompletableFuture<>();
		CompletableFuture.runAsync(() -> {
			User user = new User(name, uuid, accessToken, Optional.empty(), Optional.empty());
			//? if >=26.3 {
			/*MinecraftServicesDiscoveryService auth = MinecraftServicesDiscoveryService.create(mc.getProxy(), true);
			*///?} else
			YggdrasilAuthenticationService auth = new YggdrasilAuthenticationService(mc.getProxy());
			Services services = Services.create(auth, mc.gameDirectory);
			ProfileResult profile = services.sessionService().fetchProfile(uuid, true);
			UserApiService userApi;
			try {
				userApi = auth.createUserApiService(accessToken);
			} catch (Exception e) {
				// Same as the game at startup: without it the account still plays, with chat reporting and social off.
				userApi = UserApiService.OFFLINE;
			}
			UserApiService.UserProperties properties;
			try {
				properties = userApi.fetchProperties();
			} catch (Exception e) {
				properties = UserApiService.OFFLINE_PROPERTIES;
			}
			//? if >=26.2 {
			/*// Mojang's friends list (26.2): the game polls it for the signed-in account, so it moves too.
			FriendsService friends = auth.createFriendsService(accessToken);
			RemoteFriendListUpdateHandler friendUpdates = new RemoteFriendListUpdateHandler(friends, mc);
			PlayerSocialManager social = new PlayerSocialManager(mc, userApi, friends, friendUpdates);
			*///?} else
			PlayerSocialManager social = new PlayerSocialManager(mc, userApi);
			ClientTelemetryManager telemetry = new ClientTelemetryManager(mc, userApi, user);
			ProfileKeyPairManager keys = ProfileKeyPairManager.create(userApi, user, mc.gameDirectory.toPath());
			ReportingContext reporting = ReportingContext.create(ReportEnvironment.local(), userApi);
			UserApiService finalUserApi = userApi;
			UserApiService.UserProperties finalProperties = properties;

			mc.execute(() -> {
				MinecraftAccountAccessor game = (MinecraftAccountAccessor) mc;
				//? if >=1.21.9 {
				game.orbit$setServices(services);
				//?} else {
				/*game.orbit$setAuthenticationService(auth);
				game.orbit$setSessionService(services.sessionService());
				*///?}
				game.orbit$setUser(user);
				game.orbit$setProfileFuture(CompletableFuture.completedFuture(profile));
				game.orbit$setUserApiService(finalUserApi);
				game.orbit$setUserPropertiesFuture(CompletableFuture.completedFuture(finalProperties));
				//? if >=26.2 {
				/*// The old account's friends list stops polling; the new one starts the way the game does at startup.
				RemoteFriendListUpdateHandler oldUpdates = game.orbit$getRemoteFriendListUpdateHandler();
				if (oldUpdates != null) oldUpdates.close();
				game.orbit$setRemoteFriendListUpdateHandler(friendUpdates);
				*///?}
				game.orbit$setPlayerSocialManager(social);
				//? if >=26.2
				/*if (social.isFriendListEnabled()) friendUpdates.start();*/
				game.orbit$setTelemetryManager(telemetry);
				game.orbit$setProfileKeyPairManager(keys);
				game.orbit$setReportingContext(reporting);
				mc.updateTitle();
				done.complete(null);
			});
		}).exceptionally(error -> {
			done.completeExceptionally(error);
			return null;
		});
		return done;
	}
}
//?}
