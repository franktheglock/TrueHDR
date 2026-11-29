package com.truehdrdemo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Executes a hot-reloaded control script (ctl/cmd.txt) on the render thread. */
public final class Director {
    static final Logger LOG = LoggerFactory.getLogger("DemoRec");
    public static final int OUT_W = 1920, OUT_H = 1080;
    public static final int SS = Integer.getInteger("demo.ss", 2);
    public static final int RENDER_W = OUT_W * SS, RENDER_H = OUT_H * SS;
    static final Path CTL = Path.of(System.getProperty("demo.ctl", "ctl"));
    static final String WORLD = "TrueHdrDemoWorld";

    public static boolean camActive = false;
    public static double cx, cy, cz;
    public static float yaw, pitch, fov = 70f;

    // Deterministic clock: real-time when idle, fixed-step while capturing. Always monotonic.
    public static double shaderTime = 0, lastDt = 0;
    private static double clock = 0;
    private static long lastReal = -1;
    private static double stepSec = -1;

    private static final ArrayDeque<String> ops = new ArrayDeque<>();
    private static String op;
    private static int opFrame;
    private static CompletableFuture<?> pending;
    private static int settleOk;
    private static boolean worldStarted = false;
    private static int titleFrames = 0;

    private static List<double[]> path;
    private static int pathPos, K;
    private static boolean grabThisFrame, firstSub, lastSub;
    private static FrameSink sink;

    static void init() { LOG.info("DemoRec armed, ctl={} render={}x{}", CTL.toAbsolutePath(), RENDER_W, RENDER_H); }

    public static long clockMs(long real) {
        if (lastReal < 0) { lastReal = real; clock = real; }
        double dt = stepSec > 0 ? stepSec * 1000.0 : Math.min(real - lastReal, 250);
        lastReal = real;
        clock += dt;
        lastDt = dt / 1000.0;
        shaderTime += lastDt;
        return (long) clock;
    }

    public static void onFrameStart() {
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.level == null) { maybeStartWorld(mc); return; }
            if (mc.player == null || mc.getSingleplayerServer() == null) return;
            stepSec = -1;
            grabThisFrame = false;
            for (int guard = 0; guard < 64; guard++) {
                if (op == null) {
                    if (ops.isEmpty()) { poll(); if (ops.isEmpty()) break; }
                    op = ops.poll(); opFrame = 0; settleOk = 0; pending = null;
                    LOG.info("op: {}", op);
                }
                boolean done = step(mc, op);
                opFrame++;
                if (!done) break;
                op = null;
            }
            if (camActive) {
                mc.player.setPos(cx, cy - mc.player.getEyeHeight(), cz);
                mc.player.xo = mc.player.getX(); mc.player.yo = mc.player.getY(); mc.player.zo = mc.player.getZ();
                mc.player.setDeltaMovement(0, 0, 0);
            }
        } catch (Throwable t) {
            LOG.error("op failed: {}", op, t);
            op = null;
        }
    }

    private static void poll() throws Exception {
        Path f = CTL.resolve("cmd.txt");
        if (!Files.exists(f)) return;
        List<String> lines;
        try { lines = Files.readAllLines(f); Files.delete(f); } catch (java.io.IOException busy) { return; }
        for (String l : lines) { l = l.trim(); if (!l.isEmpty() && !l.startsWith("#")) ops.add(l); }
        Files.deleteIfExists(CTL.resolve("done.txt"));
    }

    private static boolean step(Minecraft mc, String line) throws Exception {
        String[] a = line.split("\\s+");
        MinecraftServer srv = mc.getSingleplayerServer();
        switch (a[0]) {
            case "cmd" -> {
                if (pending == null) {
                    String c = line.substring(4);
                    pending = srv.submit(() -> srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack(), c));
                }
                return pending.isDone();
            }
            case "build" -> {
                if (pending == null) {
                    Path f = Path.of(a[1]); String dim = a[2];
                    pending = srv.submit(() -> { try { Builder.run(srv, f, dim); } catch (Throwable t) { LOG.error("build", t); } });
                }
                return pending.isDone();
            }
            case "waitframes" -> { return opFrame >= Integer.parseInt(a[1]); }
            case "dim" -> { return mc.level.dimension().identifier().getPath().equals(a[1]) || opFrame > 2400; }
            case "cam" -> {
                double[] p = new double[6];
                for (int i = 0; i < 6; i++) p[i] = Double.parseDouble(a[i + 1]);
                setCam(p);
                return true;
            }
            case "camoff" -> { camActive = false; return true; }
            case "settle" -> {
                settleOk = terrainDone() ? settleOk + 1 : 0;
                int max = a.length > 1 ? Integer.parseInt(a[1]) : 1500;
                if (opFrame >= max) LOG.warn("settle timed out");
                return (opFrame > 80 && settleOk > 60) || opFrame >= max;
            }
            case "prewarm" -> { // prewarm <pathfile> <stride>
                if (opFrame == 0) { path = loadPath(Path.of(a[1])); pathPos = 0; }
                if (pathPos >= path.size()) return true;
                setCam(path.get(pathPos));
                pathPos += Integer.parseInt(a[2]);
                return false;
            }
            case "record" -> { // record <pathfile> <out> <K> <fps>
                if (opFrame == 0) {
                    path = loadPath(Path.of(a[1])); K = Integer.parseInt(a[3]);
                    sink = new FrameSink(Path.of(a[2]));
                    pathPos = -60 * K; // 1 s lead-in on the fixed clock so particles and prev-frame state settle
                }
                if (pathPos >= path.size()) {
                    sink.close(); sink = null;
                    Files.writeString(Path.of(a[2] + ".ok"), "ok");
                    return true;
                }
                stepSec = 1.0 / (Double.parseDouble(a[4]) * K);
                setCam(path.get(Math.max(0, pathPos)));
                if (pathPos >= 0) { int s = pathPos % K; firstSub = s == 0; lastSub = s == K - 1; grabThisFrame = true; }
                pathPos++;
                return false;
            }
            case "shot" -> { // shot <out> <K>
                K = Integer.parseInt(a[2]);
                if (opFrame == 0) sink = new FrameSink(Path.of(a[1]));
                if (opFrame >= K) {
                    sink.close(); sink = null; Files.writeString(Path.of(a[1] + ".ok"), "ok");
                    return true;
                }
                stepSec = 1.0 / (60.0 * K);
                firstSub = opFrame == 0; lastSub = opFrame == K - 1; grabThisFrame = true;
                return false;
            }
            case "done" -> { Files.writeString(CTL.resolve("done.txt"), "done"); return true; }
            case "exit" -> { mc.stop(); return true; }
            default -> { LOG.warn("unknown op {}", line); return true; }
        }
    }

    private static void setCam(double[] p) {
        camActive = true;
        cx = p[0]; cy = p[1]; cz = p[2]; yaw = (float) p[3]; pitch = (float) p[4]; fov = (float) p[5];
    }

    private static List<double[]> loadPath(Path f) throws Exception {
        List<double[]> l = new ArrayList<>();
        for (String s : Files.readAllLines(f)) {
            if (s.isBlank()) continue;
            String[] p = s.trim().split("\\s+");
            double[] v = new double[6];
            for (int i = 0; i < 6; i++) v[i] = Double.parseDouble(p[i]);
            l.add(v);
        }
        return l;
    }

    private static boolean terrainDone() {
        try {
            Class<?> c = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
            Object o = c.getMethod("instanceNullable").invoke(null);
            return o != null && (Boolean) c.getMethod("isTerrainRenderComplete").invoke(o);
        } catch (Throwable t) { return true; }
    }

    public static void onSceneReady(int glTex) {
        if (!grabThisFrame || sink == null) return;
        grabThisFrame = false;
        Grabber.accumulate(glTex, SS, 1.0f / K, firstSub);
        if (lastSub) sink.submit(Grabber.readPq48());
    }

    // ---- world ----
    private static void maybeStartWorld(Minecraft mc) {
        if (worldStarted || !(mc.gui.screen() instanceof TitleScreen) || mc.gui.overlay() != null) return;
        if (++titleFrames < 30) return;
        worldStarted = true;
        if (Files.exists(mc.gameDirectory.toPath().resolve("saves").resolve(WORLD).resolve("level.dat"))) {
            mc.createWorldOpenFlows().openWorld(WORLD, () -> {});
            return;
        }
        LevelSettings ls = new LevelSettings(WORLD, GameType.SPECTATOR,
                new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(WORLD, ls, new WorldOptions(1000L, false, false), Director::dims, mc.gui.screen());
    }

    private static FlatLevelSource flat(HolderLookup.Provider r, ResourceKey<Biome> biome, List<FlatLayerInfo> layers) {
        var biomes = r.lookupOrThrow(Registries.BIOME);
        return new FlatLevelSource(FlatLevelGeneratorSettings.getDefault(biomes,
                r.lookupOrThrow(Registries.STRUCTURE_SET), r.lookupOrThrow(Registries.PLACED_FEATURE))
                .withBiomeAndLayers(layers, Optional.empty(), biomes.getOrThrow(biome)));
    }

    private static WorldDimensions dims(HolderLookup.Provider r) {
        WorldDimensions n = WorldPresets.createNormalWorldDimensions(r);
        Map<ResourceKey<LevelStem>, LevelStem> m = new LinkedHashMap<>(n.dimensions());
        // Infinite ocean: floor y=40, topmost water block y=62
        m.put(LevelStem.OVERWORLD, new LevelStem(m.get(LevelStem.OVERWORLD).type(), flat(r, Biomes.FOREST, List.of(
                new FlatLayerInfo(1, Blocks.BEDROCK), new FlatLayerInfo(100, Blocks.STONE),
                new FlatLayerInfo(4, Blocks.SAND), new FlatLayerInfo(22, Blocks.WATER)))));
        // Lava sea with top block y=31, netherrack roof from y=112
        m.put(LevelStem.NETHER, new LevelStem(m.get(LevelStem.NETHER).type(), flat(r, Biomes.NETHER_WASTES, List.of(
                new FlatLayerInfo(1, Blocks.BEDROCK), new FlatLayerInfo(15, Blocks.NETHERRACK),
                new FlatLayerInfo(16, Blocks.LAVA), new FlatLayerInfo(80, Blocks.AIR),
                new FlatLayerInfo(14, Blocks.NETHERRACK), new FlatLayerInfo(1, Blocks.BEDROCK)))));
        return new WorldDimensions(m);
    }

    /** Text voxels: "P state" palette entry, "R x1 x2 y z idx", "B x1 y1 z1 x2 y2 z2 idx", "C command". */
    static final class Builder {
        static final int FLAGS = 2 | 16 | 32 | 512; // clients, known shape, no drops, no onPlace (fluids stay static)

        static void run(MinecraftServer srv, Path f, String dim) throws Exception {
            ServerLevel lvl = srv.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace(dim)));
            HolderLookup<Block> blocks = srv.registryAccess().lookupOrThrow(Registries.BLOCK);
            List<BlockState> pal = new ArrayList<>();
            List<BlockPos> connect = new ArrayList<>();
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            long n = 0, t0 = System.currentTimeMillis();
            try (BufferedReader br = Files.newBufferedReader(f)) {
                String s;
                while ((s = br.readLine()) != null) {
                    if (s.isEmpty()) continue;
                    char k = s.charAt(0);
                    if (k == 'P') {
                        try {
                            pal.add(BlockStateParser.parseForBlock(blocks, s.substring(2), false).blockState());
                        } catch (Exception e) {
                            LOG.error("BAD STATE {}: {}", s.substring(2), e.getMessage());
                            pal.add(Blocks.STONE.defaultBlockState());
                        }
                        continue;
                    }
                    if (k == 'C') {
                        connectAll(lvl, connect);
                        srv.getCommands().performPrefixedCommand(srv.createCommandSourceStack().withLevel(lvl), s.substring(2));
                        continue;
                    }
                    String[] a = s.split(" ");
                    int x1, y1, z1, x2, y2, z2, idx;
                    if (k == 'R') { x1 = i(a[1]); x2 = i(a[2]); y1 = y2 = i(a[3]); z1 = z2 = i(a[4]); idx = i(a[5]); }
                    else { x1 = i(a[1]); y1 = i(a[2]); z1 = i(a[3]); x2 = i(a[4]); y2 = i(a[5]); z2 = i(a[6]); idx = i(a[7]); }
                    BlockState st = pal.get(idx);
                    Block b = st.getBlock();
                    boolean c = b instanceof CrossCollisionBlock || b instanceof WallBlock || b instanceof StairBlock;
                    for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) for (int x = x1; x <= x2; x++) {
                        p.set(x, y, z);
                        if (lvl.getBlockState(p) != st) lvl.setBlock(p, st, FLAGS);
                        n++;
                        if (c) connect.add(p.immutable());
                    }
                }
            }
            connectAll(lvl, connect);
            LOG.info("build {}: {} blocks in {} ms", f.getFileName(), n, System.currentTimeMillis() - t0);
        }

        static void connectAll(ServerLevel lvl, List<BlockPos> l) {
            for (BlockPos q : l) {
                BlockState o = lvl.getBlockState(q);
                BlockState s = Block.updateFromNeighbourShapes(o, lvl, q);
                if (s != o && !s.isAir()) lvl.setBlock(q, s, FLAGS);
            }
            l.clear();
        }

        static int i(String s) { return Integer.parseInt(s); }
    }
}
