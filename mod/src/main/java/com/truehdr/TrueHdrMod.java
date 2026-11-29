package com.truehdr;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.truehdr.config.HdrConfig;
import com.truehdr.render.HdrPipeline;
import com.truehdr.render.IrisCompat;
import com.truehdr.render.VulkanHdrPipeline;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

public class TrueHdrMod implements ClientModInitializer {
    public static final String MOD_ID = "truehdr";
    private static final Logger LOGGER = LoggerFactory.getLogger("TrueHDR");

    private static KeyMapping keyToggleHdr;
    private static KeyMapping keyCaptureHdr;
    private static KeyMapping keyCycleDebug;

    // Optional automated capture / showcase sweep for incremental testing
    private static int autoCaptureTicksRemaining = -1;
    private static boolean autoExitAfterCapture = false;
    private static int exitCountdown = -1;
    private static String autoJoinWorld = "";
    private static boolean autoJoinTriggered = false;
    private static int titleWaitTicks = 40;
    private static boolean showcaseSweep = false;
    private static boolean caveNetherSweep = false;
    private static boolean endSweep = false;
    private static boolean heldFireSweep = false;
    private static boolean perfBench = false;
    private static int sweepPhase = 0;
    private static int sweepTimer = 0;

    @Override
    public void onInitializeClient() {
        HdrConfig.load();

        autoJoinWorld = System.getProperty("truehdr.autoJoinWorld", "").trim();
        showcaseSweep = Boolean.parseBoolean(System.getProperty("truehdr.showcaseSweep", "false"));
        caveNetherSweep = Boolean.parseBoolean(System.getProperty("truehdr.caveNetherSweep", "false"));
        endSweep = Boolean.parseBoolean(System.getProperty("truehdr.endSweep", "false"));
        heldFireSweep = Boolean.parseBoolean(System.getProperty("truehdr.heldFireSweep", "false"));
        perfBench = Boolean.parseBoolean(System.getProperty("truehdr.perfBench", "false"));
        String autoCapProp = System.getProperty("truehdr.autoCaptureTicks", "");
        if (!autoCapProp.isBlank()) {
            try {
                autoCaptureTicksRemaining = Integer.parseInt(autoCapProp.trim());
                autoExitAfterCapture = Boolean.parseBoolean(System.getProperty("truehdr.autoExit", "false"));
                LOGGER.info("[TrueHDR] Auto-capture armed: {} world ticks (autoExit={}, autoJoinWorld='{}', showcaseSweep={})",
                        autoCaptureTicksRemaining, autoExitAfterCapture, autoJoinWorld, showcaseSweep);
            } catch (NumberFormatException ignored) {}
        }

        KeyMapping.Category hdrCategory = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("truehdr", "hdr"));
        keyToggleHdr = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.truehdr.toggle", InputConstants.KEY_F8, hdrCategory));
        keyCaptureHdr = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.truehdr.capture", InputConstants.KEY_F9, hdrCategory));
        keyCycleDebug = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.truehdr.debug", InputConstants.KEY_F10, hdrCategory));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (keyToggleHdr.consumeClick()) {
                boolean next = !HdrConfig.get().enabled;
                HdrPipeline.get().setEnabled(next);
                notifyPlayer(client, "TrueHDR: " + (next ? "ON (Rec.2020 PQ)" : "OFF (SDR reference)"));
            }
            while (keyCaptureHdr.consumeClick()) {
                HdrPipeline.get().requestCapture();
                notifyPlayer(client, "TrueHDR: Capturing HDR1000 diagnostic bundle (PQ16 + Heatmap + Gamut + Stats)...");
            }
            while (keyCycleDebug.consumeClick()) {
                HdrConfig.DebugView view = HdrConfig.get().cycleDebugView();
                notifyPlayer(client, "TrueHDR Debug View: " + view.name());
            }

            // Optional automated singleplayer world join for headless/unattended verification runs
            if (!autoJoinWorld.isEmpty() && !autoJoinTriggered && client.level == null) {
                if (titleWaitTicks <= 0) {
                    autoJoinTriggered = true;
                    LOGGER.info("[TrueHDR] Auto-joining singleplayer world '{}'", autoJoinWorld);
                    client.createWorldOpenFlows().openWorld(autoJoinWorld, () -> {});
                } else {
                    titleWaitTicks--;
                }
            }

            // Automated world capture / showcase sweeps for incremental visual verification
            if (perfBench && client.level != null && client.player != null && client.getSingleplayerServer() != null) {
                runPerfBenchTick(client);
            } else if (heldFireSweep && client.level != null && client.player != null && client.getSingleplayerServer() != null) {
                runHeldFireSweepTick(client);
            } else if (endSweep && client.level != null && client.player != null && client.getSingleplayerServer() != null) {
                runEndSweepTick(client);
            } else if (caveNetherSweep && client.level != null && client.player != null && client.getSingleplayerServer() != null) {
                runCaveNetherSweepTick(client);
            } else if (showcaseSweep && client.level != null && client.player != null && client.getSingleplayerServer() != null) {
                runShowcaseSweepTick(client);
            } else if (autoCaptureTicksRemaining >= 0 && client.level != null && client.player != null) {
                if (autoCaptureTicksRemaining == 0) {
                    LOGGER.info("[TrueHDR] Triggering automated HDR1000 diagnostic capture...");
                    HdrPipeline.get().requestCapture();
                    autoCaptureTicksRemaining = -1;
                    if (autoExitAfterCapture) {
                        exitCountdown = 25;
                    }
                } else {
                    autoCaptureTicksRemaining--;
                }
            }
            if (exitCountdown >= 0) {
                if (exitCountdown == 0) {
                    LOGGER.info("[TrueHDR] Auto-exit after diagnostic capture.");
                    client.stop();
                }
                exitCountdown--;
            }
        });

        registerCommands();
        LOGGER.info("[TrueHDR] Client initialized for Minecraft 26.3.");
    }

    private static void runServerCmd(net.minecraft.client.Minecraft client, String cmd) {
        var srv = client.getSingleplayerServer();
        if (srv == null) return;
        srv.execute(() -> srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), cmd));
    }

    private static void runPerfBenchTick(net.minecraft.client.Minecraft client) {
        sweepTimer++;
        if (sweepPhase == 0 && sweepTimer == 20) {
            runServerCmd(client, "gamemode creative @a");
            runServerCmd(client, "execute in minecraft:overworld run tp @a 201.5 -58.0 200.5 90.0 6.0");
            runServerCmd(client, "time set 4200");
            runServerCmd(client, "weather clear 99999");
            HdrPipeline.get().setEnabled(true);
            sweepPhase = 1;
            sweepTimer = 0;
        } else if (sweepPhase == 1 && sweepTimer == 50) {
            HdrPipeline.get().startBench();
            sweepPhase = 2;
            sweepTimer = 0;
        } else if (sweepPhase == 2 && sweepTimer == 80) {
            String tag = IrisCompat.isShadersEnabled() ? "SolsticeHDR1000+HDR_ON" : "Vanilla+HDR_ON";
            LOGGER.info("[TrueHDR] {}", HdrPipeline.get().stopBenchAndFormat(tag));
            HdrPipeline.get().setEnabled(false);
            sweepPhase = 3;
            sweepTimer = 0;
        } else if (sweepPhase == 3 && sweepTimer == 30) {
            HdrPipeline.get().startBench();
            sweepPhase = 4;
            sweepTimer = 0;
        } else if (sweepPhase == 4 && sweepTimer == 80) {
            String tag = IrisCompat.isShadersEnabled() ? "SolsticeHDR1000+HDR_OFF" : "Vanilla+HDR_OFF";
            LOGGER.info("[TrueHDR] {}", HdrPipeline.get().stopBenchAndFormat(tag));
            HdrPipeline.get().setEnabled(true); // restore enabled=true in config!
            sweepPhase = 5;
            exitCountdown = 10;
        }
    }

    /** One capture of the held-light / on-fire sweep: run the commands, let the frame settle, capture. */
    private record SweepShot(String tag, int settleTicks, String... commands) {}

    private static final String SWEEP_CAVE = "execute in minecraft:overworld run tp @a 257.2 -61.0 200.5 90.0 6.0";
    private static final SweepShot[] HELD_FIRE_SHOTS = {
            new SweepShot("held_none", 100,
                    "gamemode creative @a", "clear @a", "effect clear @a", "time set 18000",
                    "execute in minecraft:overworld run tp @a 257.2 -59.0 200.5 90.0 6.0",
                    "execute in minecraft:overworld run fill 234 -63 188 266 -46 212 deepslate",
                    "execute in minecraft:overworld run fill 238 -61 192 262 -50 208 air",
                    "execute in minecraft:overworld run fill 238 -62 192 262 -62 208 cobbled_deepslate",
                    "execute in minecraft:overworld run fill 242 -61 193 255 -61 195 stone",
                    "execute in minecraft:overworld run fill 248 -61 193 250 -52 195 deepslate",
                    "execute in minecraft:overworld run fill 249 -61 205 251 -52 207 stone",
                    "execute in minecraft:overworld run fill 250 -61 199 251 -60 201 stone",
                    SWEEP_CAVE),
            new SweepShot("held_torch", 30, "item replace entity @a weapon.mainhand with torch", SWEEP_CAVE),
            new SweepShot("held_soul_torch", 30, "item replace entity @a weapon.mainhand with soul_torch", SWEEP_CAVE),
            new SweepShot("held_offhand_lantern", 30, "item replace entity @a weapon.mainhand with diamond_sword",
                    "item replace entity @a weapon.offhand with lantern", SWEEP_CAVE),
            new SweepShot("held_torch_shield", 30, "item replace entity @a weapon.mainhand with torch",
                    "item replace entity @a weapon.offhand with shield", SWEEP_CAVE),
            new SweepShot("held_lava_bucket", 30, "item replace entity @a weapon.offhand with air",
                    "item replace entity @a weapon.mainhand with lava_bucket", SWEEP_CAVE),
            new SweepShot("held_sea_lantern", 30, "item replace entity @a weapon.mainhand with sea_lantern", SWEEP_CAVE),
            new SweepShot("held_redstone_torch", 30, "item replace entity @a weapon.mainhand with redstone_torch", SWEEP_CAVE),
            // Fire Resistance keeps the player alive while still burning (and still showing the overlay)
            new SweepShot("onfire_cave", 14, "clear @a", "effect give @a fire_resistance infinite 0 true",
                    "effect give @a resistance infinite 4 true", "gamemode survival @a", SWEEP_CAVE,
                    "execute in minecraft:overworld run setblock 257 -61 200 fire"),
            new SweepShot("onfire_cave_torch", 30, "execute in minecraft:overworld run setblock 257 -61 200 air",
                    "item replace entity @a weapon.mainhand with torch"),
            new SweepShot("onfire_day", 60, "time set 4200", "execute in minecraft:overworld run tp @a 201.5 -60.0 200.5 90.0 0.0",
                    "execute in minecraft:overworld run fill 200 -60 200 202 -60 201 fire"),
            new SweepShot("held_torch_nether", 80, "execute in minecraft:overworld run fill 200 -60 200 202 -60 201 air",
                    "gamemode creative @a", "effect clear @a", "item replace entity @a weapon.mainhand with soul_torch",
                    "execute in minecraft:the_nether run tp @a 1.5 42.5 0.5 90.0 10.0"),
            new SweepShot("held_torch_end", 80, "item replace entity @a weapon.mainhand with torch",
                    "execute in minecraft:the_end run tp @a 57.2 74.0 35.0 125.0 12.0"),
            new SweepShot(null, 40, "clear @a", "effect clear @a", "gamemode creative @a", SWEEP_CAVE),
    };

    private static void runHeldFireSweepTick(net.minecraft.client.Minecraft client) {
        if (sweepPhase >= HELD_FIRE_SHOTS.length) return;
        SweepShot shot = HELD_FIRE_SHOTS[sweepPhase];
        sweepTimer++;
        if (sweepTimer == 20) { // The previous capture has been written by now
            for (String cmd : shot.commands()) runServerCmd(client, cmd);
        } else if (sweepTimer == 20 + shot.settleTicks()) {
            if (shot.tag() != null) {
                LOGGER.info("[TrueHDR] Held-light/on-fire capture {}/{}: {}", sweepPhase + 1, HELD_FIRE_SHOTS.length - 1, shot.tag());
                HdrPipeline.get().requestCapture(shot.tag());
            }
            sweepPhase++;
            sweepTimer = 0;
            if (sweepPhase == HELD_FIRE_SHOTS.length && autoExitAfterCapture) exitCountdown = 25;
        }
    }

    private static void runEndSweepTick(net.minecraft.client.Minecraft client) {
        sweepTimer++;
        if (sweepPhase == 0 && sweepTimer == 25) {
            runServerCmd(client, "gamemode creative @a");
            runServerCmd(client, "clear @a");
            runServerCmd(client, "execute in minecraft:the_end run tp @a 56.5 74.0 34.5 125.0 6.0");
            sweepPhase = 1;
            sweepTimer = 0;
        } else if (sweepPhase == 1 && sweepTimer == 60) {
            // Place a subtle End Rod & Crying Obsidian foreground accent on a small platform so End Rods + Pillars + Eclipse all shine
            runServerCmd(client, "execute in minecraft:the_end run fill 54 72 32 58 72 36 end_stone_bricks");
            runServerCmd(client, "execute in minecraft:the_end run setblock 54 73 33 end_rod[facing=up]");
            runServerCmd(client, "execute in minecraft:the_end run setblock 54 73 35 crying_obsidian");
            runServerCmd(client, "execute in minecraft:the_end run tp @a 57.2 74.0 35.0 125.0 2.0");
            sweepPhase = 2;
            sweepTimer = 0;
        } else if (sweepPhase == 2 && sweepTimer == 80) {
            LOGGER.info("[TrueHDR] End capture: THE_END");
            HdrPipeline.get().requestCapture("the_end");
            sweepPhase = 3;
            sweepTimer = 0;
            if (autoExitAfterCapture) {
                exitCountdown = 25;
            }
        }
    }

    private static void runCaveNetherSweepTick(net.minecraft.client.Minecraft client) {
        sweepTimer++;
        if (sweepPhase == 0 && sweepTimer == 20) {
            runServerCmd(client, "gamemode creative @a");
            runServerCmd(client, "clear @a");
            runServerCmd(client, "execute in minecraft:overworld run tp @a 259.5 -59.5 200.5 90.0 5.0");
            sweepPhase = 10;
            sweepTimer = 0;
        } else if (sweepPhase == 10 && sweepTimer == 30) {
            // Build an enclosed, zero-skylight stone/deepslate cavern with rock columns & deep dark back tunnel
            runServerCmd(client, "time set 18000");
            // Solid sealed deepslate shell (zero skylight!)
            runServerCmd(client, "fill 234 -63 188 266 -46 212 deepslate");
            // Carve cavern interior + deep receding dark tunnel behind the focal rock
            runServerCmd(client, "fill 238 -61 192 262 -50 208 air");
            runServerCmd(client, "fill 236 -61 196 242 -54 204 air");
            // Uneven cave floor (deepslate + cobbled_deepslate + stone + tuff)
            runServerCmd(client, "fill 238 -62 192 262 -62 208 cobbled_deepslate");
            runServerCmd(client, "fill 242 -61 193 255 -61 195 stone");
            runServerCmd(client, "fill 244 -61 205 256 -61 207 tuff");
            // Organic cave ribs / stalactites / central rock outcrop
            runServerCmd(client, "fill 248 -61 193 250 -52 195 deepslate");
            runServerCmd(client, "fill 249 -61 205 251 -52 207 stone");
            runServerCmd(client, "fill 245 -52 195 254 -50 205 deepslate");
            runServerCmd(client, "fill 247 -53 197 252 -52 203 cobbled_deepslate");
            // Focal stone boulder in mid-ground with ONE SINGLE TORCH!
            runServerCmd(client, "fill 250 -61 199 251 -60 201 stone");
            runServerCmd(client, "setblock 250 -59 200 cobbled_deepslate");
            runServerCmd(client, "setblock 251 -59 200 torch");
            // Subtle cave water puddle on the floor to catch warm torchlight
            runServerCmd(client, "fill 253 -62 198 256 -62 202 water");
            // Position player inside the cave looking West toward the single torch & dark tunnel beyond
            runServerCmd(client, "tp @a 259.5 -59.5 200.5 90.0 5.0");
            sweepPhase = 1;
            sweepTimer = 0;
        } else if (sweepPhase == 1 && sweepTimer == 65) {
            LOGGER.info("[TrueHDR] Cave/Nether capture 1/3: CAVE_TORCH");
            HdrPipeline.get().requestCapture("cave_torch");
            sweepPhase = 2;
            sweepTimer = 0;
        } else if (sweepPhase == 2 && sweepTimer == 15) {
            // Remove the torch completely -> pure pitch-black cave with ONLY redstone ore veins!
            runServerCmd(client, "setblock 251 -59 200 air");
            runServerCmd(client, "setblock 251 -60 200 deepslate_redstone_ore[lit=true]");
            runServerCmd(client, "setblock 251 -60 201 deepslate_redstone_ore[lit=true]");
            runServerCmd(client, "setblock 250 -59 200 deepslate_redstone_ore[lit=true]");
            runServerCmd(client, "setblock 251 -61 199 redstone_ore[lit=true]");
            runServerCmd(client, "setblock 250 -60 199 deepslate_redstone_ore[lit=false]");
            runServerCmd(client, "setblock 249 -58 195 deepslate_redstone_ore[lit=true]");
            runServerCmd(client, "setblock 250 -58 195 deepslate_redstone_ore[lit=true]");
            runServerCmd(client, "setblock 250 -59 205 redstone_ore[lit=true]");
            runServerCmd(client, "setblock 251 -59 205 deepslate_redstone_ore[lit=true]");
            // Move slightly closer to admire the glowing ruby ore veins in dark deepslate
            runServerCmd(client, "tp @a 257.2 -59.5 200.5 90.0 7.0");
            sweepPhase = 3;
            sweepTimer = 0;
        } else if (sweepPhase == 3 && sweepTimer == 50) {
            LOGGER.info("[TrueHDR] Cave/Nether capture 2/3: CAVE_REDSTONE");
            HdrPipeline.get().requestCapture("cave_redstone");
            sweepPhase = 4;
            sweepTimer = 0;
        } else if (sweepPhase == 4 && sweepTimer == 15) {
            // Teleport into The Nether right above lava sea level (y=40) with a carved rocky overlook
            runServerCmd(client, "execute in minecraft:the_nether run tp @a 0.5 42.0 0.5 90.0 8.0");
            sweepPhase = 5;
            sweepTimer = 0;
        } else if (sweepPhase == 5 && sweepTimer == 35) {
            // Ensure an unobstructed scenic Nether overlook with lava sea/fall, basalt, glowstone & quartz
            runServerCmd(client, "execute in minecraft:the_nether run fill -24 38 -12 4 54 12 air");
            runServerCmd(client, "execute in minecraft:the_nether run fill -3 38 -5 4 41 5 blackstone");
            runServerCmd(client, "execute in minecraft:the_nether run fill -24 31 -12 -4 37 12 air");
            runServerCmd(client, "execute in minecraft:the_nether run fill -24 30 -12 -4 31 12 lava");
            // Natural netherrack bridge/arch & glowing magma + glowstone cluster hanging from ceiling
            runServerCmd(client, "execute in minecraft:the_nether run fill -18 32 -12 -14 54 -6 netherrack");
            runServerCmd(client, "execute in minecraft:the_nether run fill -18 32 6 -14 54 12 netherrack");
            runServerCmd(client, "execute in minecraft:the_nether run fill -17 50 -6 -15 54 6 netherrack");
            runServerCmd(client, "execute in minecraft:the_nether run fill -16 48 -2 -15 50 1 glowstone");
            runServerCmd(client, "execute in minecraft:the_nether run fill -15 47 -1 -15 48 0 glowstone");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -15 50 7 lava");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -14 39 -6 magma_block");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -14 38 -7 magma_block");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -14 40 6 nether_quartz_ore");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -14 41 6 nether_gold_ore");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -3 42 -3 soul_lantern");
            runServerCmd(client, "execute in minecraft:the_nether run setblock -3 42 3 crimson_fungus");
            runServerCmd(client, "execute in minecraft:the_nether run tp @a 1.5 42.5 0.5 90.0 10.0");
            sweepPhase = 6;
            sweepTimer = 0;
        } else if (sweepPhase == 6 && sweepTimer == 65) {
            LOGGER.info("[TrueHDR] Cave/Nether capture 3/3: NETHER");
            HdrPipeline.get().requestCapture("nether");
            sweepPhase = 7;
            sweepTimer = 0;
            if (autoExitAfterCapture) {
                exitCountdown = 25;
            }
        }
    }

    private static void runShowcaseSweepTick(net.minecraft.client.Minecraft client) {
        sweepTimer++;
        if (sweepPhase == 0 && sweepTimer == 30) {
            // Build a scenic HDR1000 showcase pavilion facing West (yaw=90) toward the sunset sun
            runServerCmd(client, "gamerule doDaylightCycle false");
            runServerCmd(client, "gamerule doWeatherCycle false");
            runServerCmd(client, "weather clear 99999");
            runServerCmd(client, "gamemode creative @a");
            runServerCmd(client, "clear @a");
            // Clear air & lay lush grass terrace
            runServerCmd(client, "fill 170 -60 182 206 -42 218 air");
            runServerCmd(client, "fill 170 -63 182 206 -61 218 grass_block");
            // Reflective water pond with sand riverbed for caustics + depth absorption
            runServerCmd(client, "fill 180 -63 190 196 -62 210 sand");
            runServerCmd(client, "fill 181 -62 191 195 -61 209 water");
            runServerCmd(client, "fill 183 -63 193 193 -63 207 gravel");
            // Stone brick border & bridge/archway casting crisp shadows
            runServerCmd(client, "fill 179 -61 190 179 -61 210 stone_bricks");
            runServerCmd(client, "fill 197 -61 190 197 -61 210 stone_bricks");
            runServerCmd(client, "fill 179 -60 195 180 -54 196 stone_bricks");
            runServerCmd(client, "fill 179 -60 204 180 -54 205 stone_bricks");
            runServerCmd(client, "fill 179 -54 195 180 -53 205 stone_bricks");
            runServerCmd(client, "fill 179 -53 197 180 -53 203 oak_planks");
            // Leafy oak trees flanking the arch for foliage SSS + dappled shadows
            runServerCmd(client, "fill 181 -60 188 181 -54 188 oak_log");
            runServerCmd(client, "fill 179 -55 186 183 -52 190 oak_leaves[persistent=true]");
            runServerCmd(client, "fill 181 -60 212 181 -54 212 oak_log");
            runServerCmd(client, "fill 179 -55 210 183 -52 214 oak_leaves[persistent=true]");
            // Recessed lava trough, lanterns, soul lanterns, sea lantern, gold/diamond/redstone/amethyst
            runServerCmd(client, "fill 187 -61 189 191 -61 190 obsidian");
            runServerCmd(client, "fill 188 -61 189 190 -61 189 lava");
            runServerCmd(client, "setblock 180 -55 197 lantern[hanging=true]");
            runServerCmd(client, "setblock 180 -55 203 soul_lantern[hanging=true]");
            runServerCmd(client, "setblock 196 -60 194 torch");
            runServerCmd(client, "setblock 196 -60 206 soul_torch");
            runServerCmd(client, "setblock 184 -60 191 glowstone");
            runServerCmd(client, "setblock 184 -60 209 sea_lantern");
            runServerCmd(client, "setblock 192 -60 209 redstone_block");
            runServerCmd(client, "setblock 190 -60 209 gold_block");
            runServerCmd(client, "setblock 188 -60 209 diamond_block");
            runServerCmd(client, "setblock 186 -60 209 amethyst_block");
            // Stained glass panels near arch for colored translucent shadows!
            runServerCmd(client, "fill 180 -59 198 180 -56 198 red_stained_glass");
            runServerCmd(client, "fill 180 -59 202 180 -56 202 cyan_stained_glass");
            // Position player overlooking the water pond & arch facing West (toward sun at sunset)
            runServerCmd(client, "time set 4200");
            runServerCmd(client, "tp @a 201.5 -58.0 200.5 90.0 6.0");
            sweepPhase = 1;
            sweepTimer = 0;
        } else if (sweepPhase == 1 && sweepTimer == 70) {
            LOGGER.info("[TrueHDR] Showcase capture 1/3: DAY");
            HdrPipeline.get().requestCapture("day");
            sweepPhase = 2;
            sweepTimer = 0;
        } else if (sweepPhase == 2 && sweepTimer == 15) {
            runServerCmd(client, "time set 12520");
            runServerCmd(client, "tp @a 201.5 -58.0 200.5 90.0 -2.0");
            sweepPhase = 3;
            sweepTimer = 0;
        } else if (sweepPhase == 3 && sweepTimer == 45) {
            LOGGER.info("[TrueHDR] Showcase capture 2/3: SUNSET");
            HdrPipeline.get().requestCapture("sunset");
            sweepPhase = 4;
            sweepTimer = 0;
        } else if (sweepPhase == 4 && sweepTimer == 15) {
            runServerCmd(client, "time set 18000");
            runServerCmd(client, "tp @a 201.5 -58.0 200.5 90.0 8.0");
            sweepPhase = 5;
            sweepTimer = 0;
        } else if (sweepPhase == 5 && sweepTimer == 45) {
            LOGGER.info("[TrueHDR] Showcase capture 3/3: NIGHT");
            HdrPipeline.get().requestCapture("night");
            sweepPhase = 6;
            sweepTimer = 0;
            if (autoExitAfterCapture) {
                exitCountdown = 25;
            }
        }
    }

    private static void notifyPlayer(net.minecraft.client.Minecraft client, String msg) {
        LOGGER.info("[TrueHDR] {}", msg);
        if (client.player != null) {
            client.player.sendOverlayMessage(Component.literal("§6[HDR1000] §r" + msg));
        }
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("hdr")
                        .then(ClientCommands.literal("status").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §r" + HdrPipeline.get().getStatusSummary()));
                            return 1;
                        }))
                        .then(ClientCommands.literal("toggle").executes(ctx -> {
                            boolean next = !HdrConfig.get().enabled;
                            HdrPipeline.get().setEnabled(next);
                            ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §rOutput " + (next ? "ENABLED" : "DISABLED")));
                            return 1;
                        }))
                        .then(ClientCommands.literal("capture").executes(ctx -> {
                            HdrPipeline.get().requestCapture();
                            ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §rCaptured HDR1000 diagnostic bundle to hdr_captures/"));
                            return 1;
                        }))
                        .then(ClientCommands.literal("peak")
                                .then(ClientCommands.argument("nits", FloatArgumentType.floatArg(250f, 4000f))
                                        .executes(ctx -> {
                                            float v = FloatArgumentType.getFloat(ctx, "nits");
                                            HdrConfig cfg = HdrConfig.get();
                                            cfg.peakNits = v;
                                            cfg.save();
                                            HdrPipeline.get().syncMetadata();
                                            ctx.getSource().sendFeedback(Component.literal(String.format(Locale.US, "§6[HDR1000] §rPeak luminance set to %.0f nits", v)));
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("matchwindows")
                                .then(ClientCommands.argument("enabled", BoolArgumentType.bool())
                                        .executes(ctx -> {
                                            HdrConfig cfg = HdrConfig.get();
                                            cfg.matchWindowsSdrWhite = BoolArgumentType.getBool(ctx, "enabled");
                                            cfg.save();
                                            ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §rMatch Windows SDR white (Vulkan): " + cfg.matchWindowsSdrWhite));
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("paper")
                                .then(ClientCommands.argument("nits", FloatArgumentType.floatArg(80f, 600f))
                                        .executes(ctx -> {
                                            float v = FloatArgumentType.getFloat(ctx, "nits");
                                            HdrConfig cfg = HdrConfig.get();
                                            VulkanHdrPipeline.get().beginManualWhiteOverride();
                                            cfg.paperWhiteNits = v;
                                            cfg.save();
                                            ctx.getSource().sendFeedback(Component.literal(String.format(Locale.US, "§6[HDR1000] §rPaper white set to %.0f nits", v)));
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("ui")
                                .then(ClientCommands.argument("nits", FloatArgumentType.floatArg(80f, 600f))
                                        .executes(ctx -> {
                                            float v = FloatArgumentType.getFloat(ctx, "nits");
                                            HdrConfig cfg = HdrConfig.get();
                                            VulkanHdrPipeline.get().beginManualWhiteOverride();
                                            cfg.uiNits = v;
                                            cfg.save();
                                            ctx.getSource().sendFeedback(Component.literal(String.format(Locale.US, "§6[HDR1000] §rUI brightness set to %.0f nits", v)));
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("mode")
                                .then(ClientCommands.argument("mode", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String m = StringArgumentType.getString(ctx, "mode").toUpperCase(Locale.ROOT);
                                            try {
                                                HdrConfig cfg = HdrConfig.get();
                                                cfg.mode = HdrConfig.Mode.valueOf(m);
                                                cfg.save();
                                                IrisCompat.invalidate();
                                                ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §rMode set to " + cfg.mode));
                                                return 1;
                                            } catch (IllegalArgumentException e) {
                                                ctx.getSource().sendError(Component.literal("Valid modes: AUTO, HDR1000_NATIVE, SDR_CALIBRATED"));
                                                return 0;
                                            }
                                        })))
                        .then(ClientCommands.literal("debug")
                                .then(ClientCommands.argument("view", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String v = StringArgumentType.getString(ctx, "view").toUpperCase(Locale.ROOT);
                                            try {
                                                HdrConfig cfg = HdrConfig.get();
                                                cfg.debugView = HdrConfig.DebugView.valueOf(v);
                                                cfg.save();
                                                ctx.getSource().sendFeedback(Component.literal("§6[HDR1000] §rDebug view set to " + cfg.debugView));
                                                return 1;
                                            } catch (IllegalArgumentException e) {
                                                ctx.getSource().sendError(Component.literal("Valid views: OFF, HEATMAP, GAMUT, SPLIT, PATTERN"));
                                                return 0;
                                            }
                                        })))
                ));
    }
}
