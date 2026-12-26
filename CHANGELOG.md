# Changelog

What changed in each Orbit Client release. The release build copies the section for its version
onto the GitHub release page (and the Discord announcement), so write it for players: what they
will notice, then what was fixed, with the Minecraft versions it affects. A release without a
section here does not build.

## v1.1.14-beta.1

**Beta: encrypted friend messages in game, and security fixes for friends and Party Chat, on 1.15 to 26.4.**

- **End-to-end encrypted friend messages.** When you and a friend both have an Orbit that supports it, only the two of
  you can read your messages, not even Orbit's server. The chat says Encrypted; click that for a safety code to compare.
  This goes with Orbit Launcher v0.7.0-beta.1: chats encrypted there can now be read in game too.
- **Server invites are safer.** A friend's invite only works if you asked to join them, and Friends now shows the
  server's address next to JOIN.
- With **Appear Online** off, the server you're on is no longer sent to Orbit at all.
- A message or friend request can't go out from the wrong account if you switch accounts right after sending it.
- Party Chat ignores repeated voice packets, and a damaged one can't stop you hearing the call.
- Oversized GIFs are refused before they load, and a profile name from someone else's config can't point outside
  Orbit's own folder.

## v1.1.13

**Orbit Client for Minecraft 26.4.**

- **Minecraft 26.4 is supported:** the whole client, from the menu and wardrobe to every HUD mod, cosmetics and
  Party Chat, now has a jar for 26.4. Orbit Launcher picks it for 26.4 instances by itself. Needs Fabric API.
- On 26.4, waypoints tell a server's worlds apart by their spawn point only, because 26.4 no longer sends the
  world's seed to players. Worlds you've already linked keep their waypoints.
- Every version from 1.15 to 26.3 works as before.

## v1.1.12

**Party Chat: voice calls with your Orbit friends on any server, Ask to join, and fixes for Minecraft 26.x.**

Everything from the 1.1.12 betas, now for everyone. Party Chat is still marked Beta and works on Windows for now.

- **Party Chat.** Call a friend from the Friends screen (or from Orbit Launcher) and talk wherever you both are,
  even on different servers or in singleplayer. Up to 8 people per call. The Party Chat HUD shows who's in the
  call and who's talking; answer with Y, decline with N. It's voice activated by default (Push to Talk is in the
  mod's settings), incoming calls play a ringtone, and voice is encrypted. Blocked players can't call you.
- **Calls move between the launcher and the game.** A call started in Orbit Launcher keeps going while Minecraft
  loads; press Y or use MOVE CALL HERE in Friends to bring it into the game.
- **Microphone, Speakers and Noise Suppression** in the Party Chat mod's settings. Noise Suppression uses
  RNNoise, an AI denoiser built into Orbit Client: on High it removes about 27 dB of background noise between
  words (fans, typing, hum), and Low lets a little through. It needs no download.
- **GIFs and group calls** from Orbit Launcher show up in game too (G-rated GIFs only).
- **Your server stays private.** Friends only see well-known public servers like Hypixel by name; any other
  server shows as "Playing on a server" and its address is never sent to friends.
- **Ask to join.** For a friend on a server that isn't shown, Friends has ASK TO JOIN instead of JOIN. They pick
  LET IN or NOT NOW, and if they let you in, JOIN appears for 15 minutes without the address ever being shown.
- Fixed: switching accounts from the title screen didn't work on Minecraft 26.1 to 26.3 (on 26.2 and 26.3
  your Minecraft friends list moves to the new account too).
- Fixed: freelook (and every Orbit key you hold) let go after a moment with mods such as Ixeris, part of
  Fabulously Optimized.
- Orbit Launcher's Discord status follows where you are in the game. Minecraft 1.15 to 26.3.

## v1.1.12-beta.6

**Beta: much stronger noise suppression in Party Chat.**

- Party Chat's Noise Suppression is now RNNoise, the AI denoiser used by Crispy, built into Orbit Client:
  a small neural network that keeps your voice and takes out fans, typing, hum and traffic. On High it removes
  about 27 dB of background noise between words (the old suppressor managed 10 dB); Low lets a little through.
- It runs inside the game (about 1% of one CPU core, 10 ms of delay) and needs no download. Minecraft 1.15 to 26.3.

## v1.1.12-beta.5

**Beta: Ask to join, and your server stays private.**

- **Friends only see well-known public servers.** On Hypixel, CubeCraft, Wynncraft and other big public
  servers your friends see "Playing on hypixel.net" and can Join. Any other server now shows as "Playing on
  a server", and its address is never sent to friends.
- **Ask to join.** For a friend on a server that isn't shown, Friends has ASK TO JOIN instead of JOIN. They
  get a notification and pick LET IN or NOT NOW in your chat; if they let you in, a JOIN button appears for
  15 minutes. The address goes only to you and isn't shown. Works with Orbit Launcher 0.6.11-beta.6.
- Orbit Launcher's Discord status now shows where you are (a server, singleplayer, Realms or the menus)
  and updates when you leave a server. Needs Orbit Launcher 0.6.11-beta.6. Minecraft 1.15 to 26.3.

## v1.1.12-beta.4

**Beta: pick your microphone and speakers for Party Chat, and noise suppression.**

- Party Chat's settings have Microphone and Speakers: choose which headset, mic or speakers calls use
  instead of Windows' default. Change them during a call and it switches straight away. The ringtone
  rings on the speakers you choose.
- Noise Suppression (Off, Low, High; High by default) takes steady background noise like fans, hum and
  hiss out of your microphone before it's sent, so friends hear you and not your PC. It also keeps
  background noise from setting off voice activation.
- Windows only for now. Minecraft 1.15 to 26.3.

## v1.1.12-beta.3

**Beta: account switching and freelook fixed on Minecraft 26.x.**

- Fixed: switching accounts from the title screen didn't work on Minecraft 26.1 to 26.3. On 26.2 and
  26.3 your Minecraft friends list moves to the new account too.
- Fixed: freelook let go after a moment while you held its key, with mods such as Ixeris (part of
  Fabulously Optimized). The same fix applies to every Orbit key you hold down. Minecraft 1.15 to 26.3.

## v1.1.12-beta.2

**Beta: move a call from Orbit Launcher into the game, a ringtone, and GIFs in chat.**

- A call you start in Orbit Launcher now stays there when the game opens, so you aren't cut off while
  Minecraft loads. The Party Chat HUD then shows "Y: move call here": press it, or use MOVE CALL HERE in
  the Friends screen, to talk in game.
- Fixed: in-game calls didn't send your voice unless you held B. Party Chat is now voice activated by
  default, like the launcher. Push to Talk is still in the mod's settings (How to Talk), and the HUD shows
  the key while it's on.
- Incoming calls play a ringtone until you answer or decline. Set its volume, or turn it off, with
  Ringtone Volume in the mod's settings.
- GIFs sent from Orbit Launcher play in the Friends screen's chat. Only family-friendly (G-rated) GIFs are
  shown.
- Group calls from Orbit Launcher's new groups ring here like any other call.
- Windows only for now. Minecraft 1.15 to 26.3.

## v1.1.12-beta.1

**Beta: Party Chat, voice calls with your Orbit friends on any server.**

This is a beta build for testers. Turn on Settings > Beta & help > Be a beta tester in Orbit Launcher
to get it. If something goes wrong, use Get logs there and send the zip in your report.

- Call a friend from the Friends screen (or from Orbit Launcher) and talk wherever you both are, even on
  different servers or in singleplayer. Up to 8 people in a call; invite more from the call.
- The Party Chat HUD shows who's in the call and who's talking. Push to Talk is on B, answer an incoming
  call with Y and decline it with N (change them in the Party Chat mod's settings).
- Voice is encrypted between you and Party Chat's relay, and blocked players can't call you or join your
  call.
- Windows only for now. Minecraft 1.15 to 26.3.

## v1.1.11

**New Minecraft-style icons, tidier menus, and your advent calendar cosmetics where you can find them.**

- Every icon in the Orbit menus is redrawn as pixel art in the style of Minecraft's own items: a diamond
  chestplate for Armor Status, a clock, a spyglass for Zoom, a torch for Fullbright, a chest for Item
  Counter and so on. Mods that are switched off show their icon dimmed.
- Wardrobe: the cosmetics you own come first. The advent calendar's limited editions were added at the end
  of each list, past what fits on the wardrobe ring, so it looked like they were missing. Searching
  "christmas", "xmas", "advent" or "limited" finds them all.
- Mod settings: long setting names no longer run under their switch or button, and number values line up.
- Long text ends with "..." instead of being squeezed into a smaller, broken-looking size.
- The mod menu's category labels no longer cross the coloured arcs, and the help line sits under the ring
  instead of on top of the hotbar.
- The crosshair editor shows that it scrolls instead of looking cut off.
- HUD mods always stay on screen: Potion Effects no longer runs off the right edge.
- Waypoints: a clearer world bar, and pins and skulls have their own icons.
- Menus and icons: Minecraft 1.15 to 26.3. Wardrobe order: every version, 1.8.9 to 26.3.

## v1.1.10

**Borderless Fullscreen, like Lunar's.**

- New mod in the Right Shift menu (Mechanic): **Borderless Fullscreen**. With it on, fullscreen (F11 or
  Video Settings) becomes a borderless window covering your screen instead of exclusive fullscreen, so
  Alt+Tab and a second monitor switch instantly, with no black flash and no getting stuck in the game.
- F11 still switches back to a normal window, and turning the mod off goes back to normal fullscreen.
- On Minecraft 1.15 to 26.3 (on 26.3 it switches on the game's own borderless mode). macOS keeps its own
  fullscreen, which already works this way. Not on 1.8.9 to 1.13.2 yet.

## v1.1.9

**Fixes a crash in Edit HUD on Minecraft 26.2 and newer.**

- Opening Edit HUD from the main menu (before joining a world) no longer crashes the game. The Armor
  Status, Item Counter and Waila example items now appear once you have joined a world.
- Mod icons in the Orbit menu can no longer crash the game on the main menu for the same reason.
- Affects Minecraft 26.2 and 26.3; other versions only get the safer code.

## v1.1.8

**The Christmas advent calendar: 24 limited-edition cosmetics, one for every day from December 1st to 24th.**

- Open each day's door in the advent calendar on Orbit Launcher's Play page to claim that day's cosmetic.
  Each one can only be claimed on its own day, so they really are limited editions.
- The 24: Santa Hat, Candy Cane, Snowflake Halo, Gingerbread Buddy, Reindeer Nose, Holly Crown, Gift
  Backpack, Wreath, Tree Topper, Mini Snowman, Snow Goggles, Stocking, Bauble, Reindeer Antlers,
  Peppermint Orbit, Ice Crown, Frost Wings, Festive Cape, North Star, Knitted Scarf, Cookie Crumbs, Elf
  Hat, Snow Globe and the Christmas Star Aura on Christmas Eve.
- Claimed ones appear in your wardrobe (press Refresh). Ones you don't have yet tell you which December
  day they belong to.
- On every Minecraft version Orbit Client supports, 1.8.9 to 26.3.

## v1.1.7

**Security fix for cosmetics and friends sign-in, on every Minecraft version. Please update.**

- **Fixed: someone on your network could log into Minecraft servers as you.** Orbit Client signed in
  to the cosmetics server over plain HTTP and signed whatever "challenge" it received with Mojang.
  Someone on the same Wi-Fi, or anyone who could fake the server, could hand over a real server's
  login value and join that server (for example Hypixel) under your name. Orbit Client now mixes a
  random number of its own into what it signs, so the value can't match any other server.
- **Cosmetics and friends now use HTTPS** (`orbit-social.minearcade.org`), so friend lists, messages,
  loadouts and the sign-in can't be read or changed on the way.
- A reply from the server larger than 1 MB is refused instead of filling the game's memory, so a
  fake or broken server can no longer crash the game this way.

## v1.1.6

- **Fixed: typing on Minecraft 26.3.** Nothing could be typed in Orbit's menu (Right Shift) or in
  the wardrobe's search box. 26.3 only sends typed text to the game while a screen asks for it,
  and Orbit's screens now ask.

## v1.1.5

- **Fixed: Motion Blur on 26.3.** Turning it on threw you out of the world, because its shader
  didn't compile on that version.
- **Fixed: a crash on 26.2 and 26.3** when copying a chat message with shift-click. The same fault
  was in the Chat mod's stacking of repeated messages, which is fixed too.

## v1.1.4

- **Fixed: clicking on 26.3.** Nothing in Orbit's screens reacted to a left click, because 26.3
  numbers the mouse buttons differently.
- **Many more Minecraft versions:** everything from 1.15 to 1.19.4 joins 1.20 to 26.3, so every
  release from 1.15 to 26.3 has the full client.
- The cosmetics-only builds for 1.8 to 1.14 are part of every release, so Orbit Launcher can
  install them too.
- **Cosmetics draw about three times faster:** flat areas of a model are drawn as one face instead
  of one per voxel.
- Fixed: options failed to save while 26.3 started (the Zoom module asked for the player too early).
