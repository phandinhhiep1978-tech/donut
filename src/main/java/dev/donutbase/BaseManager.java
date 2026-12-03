package dev.donutbase;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.block.BlockState;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Spawns bases as records only. The real blocks (hull, hole, schematic, markers) are written
 * when a player digs down near the base, so nothing exists in the world for ESP/Freecam to see before that.
 */
final class BaseManager {
    /** A planned base. The hole interior is minX..minX+sx-1, minY..minY+sy-1, minZ..minZ+sz-1. */
    static final class Base {
        final int id, minX, minY, minZ, sx, sy, sz;
        final String world, schem;
        final long seed;
        boolean revealed, busy, failed;

        Base(int id, String world, String schem, int minX, int minY, int minZ, int sx, int sy, int sz, long seed) {
            this.id = id;
            this.world = world;
            this.schem = schem;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.seed = seed;
        }

        double cx() {
            return minX + sx / 2.0;
        }

        double cz() {
            return minZ + sz / 2.0;
        }
    }

    private record Spot(BlockVector3 p, BlockFace f) {}

    /** World-space geometry used while placing markers. */
    private record Ctx(Base b, Random rnd, int x0, int y0, int z0, int x1, int y1, int z1,
                       int fx0, int fz0, int fx1, int fz1, int fy1, Clipboard clip, BlockVector3 pmin) {
        boolean inSchem(int x, int y, int z) {
            return x >= fx0 && x <= fx1 && z >= fz0 && z <= fz1 && y <= fy1;
        }
    }

    private static final boolean PAPER = hasClass("io.papermc.paper.event.player.AsyncChatEvent");

    private final DonutBaseSpawner plugin;
    private final File dataFile;
    private final List<Base> bases = new ArrayList<>();
    private int nextId = 1;

    BaseManager(DonutBaseSpawner plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "bases.yml");
        load();
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    void start() {
        long every = Math.max(1, cfg().getLong("reveal.check-interval-ticks", 10));
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, every);
    }

    void onReload() {
        for (Base b : bases) b.failed = false;
    }

    // ---------------------------------------------------------------- schematics

    private File schemDir() {
        return new File(plugin.getDataFolder(), "schematics");
    }

    private File[] schematics() {
        File[] fs = schemDir().listFiles(f -> f.isFile()
                && (f.getName().toLowerCase().endsWith(".schem") || f.getName().toLowerCase().endsWith(".schematic")));
        if (fs == null) return new File[0];
        Arrays.sort(fs);
        return fs;
    }

    List<String> schematicNames() {
        List<String> out = new ArrayList<>();
        for (File f : schematics()) out.add(f.getName());
        return out;
    }

    private static String stem(File f) {
        String n = f.getName();
        return n.substring(0, n.lastIndexOf('.'));
    }

    private Clipboard read(File f) throws IOException {
        ClipboardFormat fmt = ClipboardFormats.findByFile(f);
        if (fmt == null) throw new IOException("Định dạng schematic không được hỗ trợ: " + f.getName());
        try (FileInputStream in = new FileInputStream(f); ClipboardReader r = fmt.getReader(in)) {
            return r.read();
        }
    }

    // ---------------------------------------------------------------- spawn

    Base spawn(String name) throws Exception {
        FileConfiguration c = cfg();
        World w = Bukkit.getWorld(c.getString("world", "world"));
        if (w == null) throw new IllegalStateException("Không tìm thấy world '" + c.getString("world", "world") + "'.");
        File[] files = schematics();
        if (files.length == 0) {
            throw new IllegalStateException("Thư mục plugins/DonutBaseSpawner/schematics đang trống.");
        }
        File f = name == null
                ? files[ThreadLocalRandom.current().nextInt(files.length)]
                : Arrays.stream(files)
                        .filter(x -> x.getName().equalsIgnoreCase(name) || stem(x).equalsIgnoreCase(name))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Không có schematic '" + name + "'."));
        BlockVector3 dim = read(f).getDimensions();

        // Hole size: pick (fixed or random), then grow so it always covers the schematic plus padding.
        int pad = Math.max(1, c.getInt("hole.min-padding", 5));
        boolean fixed = "FIXED".equalsIgnoreCase(c.getString("hole.mode", "RANDOM"));
        boolean square = "SQUARE".equalsIgnoreCase(c.getString("hole.shape", "RECTANGLE"));
        int hx = fixed ? c.getInt("hole.fixed.length", 40)
                : between(c.getInt("hole.random.min-length", 30), c.getInt("hole.random.max-length", 50));
        int hz = fixed ? c.getInt("hole.fixed.width", 40)
                : between(c.getInt("hole.random.min-width", 30), c.getInt("hole.random.max-width", 50));
        int hh = fixed ? c.getInt("hole.fixed.height", 20)
                : between(c.getInt("hole.random.min-height", 15), c.getInt("hole.random.max-height", 25));
        hx = Math.max(hx, dim.getX() + 2 * pad);
        hz = Math.max(hz, dim.getZ() + 2 * pad);
        if (square) hx = hz = Math.max(hx, hz);
        hh = Math.max(hh, dim.getY() + pad);

        // Depth: hull top (= floor + height) must stay <= max-y and never above the hard cap Y=30.
        int top = Math.min(c.getInt("max-y", 25), 30);
        int low = Math.max(c.getInt("min-y", -50), w.getMinHeight() + 1);
        if (top - hh < low) {
            throw new IllegalStateException("Hố cao " + hh + " không vừa khoảng Y " + low + ".." + top
                    + " (tăng khoảng Y hoặc giảm hole.*.height).");
        }
        int y = between(low, top - hh);

        // Position: random inside the zone, far enough from other bases, inside the world border.
        Location sp = w.getSpawnLocation();
        boolean useSpawn = c.getBoolean("use-world-spawn", true);
        int cx0 = useSpawn ? sp.getBlockX() : c.getInt("center-x", 0);
        int cz0 = useSpawn ? sp.getBlockZ() : c.getInt("center-z", 0);
        int half = Math.max(1, c.getInt("zone-size", 30000) / 2);
        double minDist = c.getDouble("min-distance", 300);
        for (int i = 0; i < 100; i++) {
            int cx = cx0 + between(-half, half);
            int cz = cz0 + between(-half, half);
            boolean tooClose = false;
            for (Base o : bases) {
                if (o.world.equals(w.getName()) && Math.hypot(o.cx() - cx, o.cz() - cz) < minDist) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose || !w.getWorldBorder().isInside(new Location(w, cx, y, cz))) continue;
            Base b = new Base(nextId++, w.getName(), f.getName(), cx - hx / 2, y, cz - hz / 2, hx, hh, hz,
                    ThreadLocalRandom.current().nextLong());
            bases.add(b);
            save();
            return b;
        }
        throw new IllegalStateException("Không tìm được vị trí hợp lệ sau 100 lần thử (thử giảm min-distance).");
    }

    List<String> describeAll() {
        List<String> out = new ArrayList<>();
        for (Base b : bases) {
            out.add("#" + b.id + " " + b.world + " X=" + (int) b.cx() + " Y=" + b.minY + " Z=" + (int) b.cz()
                    + " " + b.schem + " [" + (b.failed ? "LỖI" : b.revealed ? "đã hiện" : "đang ẩn") + "]");
        }
        if (out.isEmpty()) out.add("(chưa có base nào)");
        return out;
    }

    // ---------------------------------------------------------------- reveal trigger

    private void tick() {
        double triggerY = cfg().getDouble("reveal.trigger-y", 25);
        double radius = cfg().getDouble("reveal.trigger-radius", 64);
        for (Base b : bases) {
            if (b.revealed || b.busy || b.failed) continue;
            // Never trigger while the player could already stand inside the hull.
            double r = Math.max(radius, Math.hypot(b.sx, b.sz) / 2 + 8);
            for (Player p : Bukkit.getOnlinePlayers()) {
                Location l = p.getLocation();
                if (l.getY() <= triggerY && l.getWorld().getName().equals(b.world)
                        && Math.hypot(l.getX() - b.cx(), l.getZ() - b.cz()) <= r) {
                    reveal(b);
                    break;
                }
            }
        }
    }

    /** Loads the chunks around the base, then builds it on the main thread. */
    void reveal(Base b) {
        World w = Bukkit.getWorld(b.world);
        if (w == null || b.revealed || b.busy || b.failed) return;
        b.busy = true;
        List<int[]> chunks = new ArrayList<>();
        List<CompletableFuture<?>> loads = new ArrayList<>();
        for (int cx = (b.minX - 1) >> 4; cx <= (b.minX + b.sx) >> 4; cx++) {
            for (int cz = (b.minZ - 1) >> 4; cz <= (b.minZ + b.sz) >> 4; cz++) {
                chunks.add(new int[] {cx, cz});
                w.addPluginChunkTicket(cx, cz, plugin);
                if (PAPER) loads.add(w.getChunkAtAsync(cx, cz, true));
                else w.getChunkAt(cx, cz);
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture<?>[0])).whenComplete((v, err) ->
                Bukkit.getScheduler().runTask(plugin, () -> finish(w, b, chunks, err)));
    }

    private void finish(World w, Base b, List<int[]> chunks, Throwable err) {
        try {
            if (err != null) throw new IllegalStateException("không tải được chunk", err);
            build(w, b);
            b.revealed = true;
            save();
            plugin.getLogger().info("Base #" + b.id + " đã hiện tại X=" + (int) b.cx() + " Y=" + b.minY
                    + " Z=" + (int) b.cz() + " (" + b.schem + ")");
        } catch (Exception e) {
            b.failed = true;
            plugin.getLogger().log(Level.SEVERE, "Không tạo được base #" + b.id + " (" + b.schem
                    + "); sẽ không thử lại tới khi /donutbase reload", e);
        } finally {
            for (int[] ch : chunks) w.removePluginChunkTicket(ch[0], ch[1], plugin);
            b.busy = false;
        }
    }

    // ---------------------------------------------------------------- build

    private void build(World w, Base b) throws Exception {
        FileConfiguration c = cfg();
        Clipboard clip = read(new File(schemDir(), b.schem));
        BlockVector3 dim = clip.getDimensions();
        if (dim.getX() > b.sx || dim.getY() > b.sy || dim.getZ() > b.sz) {
            throw new IllegalStateException("Schematic " + b.schem + " lớn hơn hố đã lưu (file bị thay đổi?)");
        }
        // Centered horizontally, standing on the hole floor.
        BlockVector3 pmin = BlockVector3.at(b.minX + (b.sx - dim.getX()) / 2, b.minY, b.minZ + (b.sz - dim.getZ()) / 2);
        BlockVector3 pasteAt = pmin.add(clip.getOrigin()).subtract(clip.getMinimumPoint());

        try (EditSession es = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(w))) {
            if (c.getBoolean("hole.hull-enabled", true)) {
                Material hull = mat(c.getString("hole.hull-material"), Material.STONE);
                es.setBlocks(box(b.minX - 1, b.minY - 1, b.minZ - 1, b.minX + b.sx, b.minY + b.sy, b.minZ + b.sz),
                        state(hull));
            }
            es.setBlocks(box(b.minX, b.minY, b.minZ, b.minX + b.sx - 1, b.minY + b.sy - 1, b.minZ + b.sz - 1),
                    state(Material.AIR));
            Operations.complete(new ClipboardHolder(clip).createPaste(es).to(pasteAt).ignoreAirBlocks(true).build());
            placeMarkers(es, b, clip, pmin);
        }
    }

    // ---------------------------------------------------------------- markers

    private void placeMarkers(EditSession es, Base b, Clipboard clip, BlockVector3 pmin) throws Exception {
        FileConfiguration c = cfg();
        ConfigurationSection list = c.getConfigurationSection("markers.list");
        if (!c.getBoolean("markers.enabled", true) || list == null) return;
        BlockVector3 dim = clip.getDimensions();
        Ctx ctx = new Ctx(b, new Random(b.seed), b.minX, b.minY, b.minZ,
                b.minX + b.sx - 1, b.minY + b.sy - 1, b.minZ + b.sz - 1,
                pmin.getX(), pmin.getZ(), pmin.getX() + dim.getX() - 1, pmin.getZ() + dim.getZ() - 1,
                pmin.getY() + dim.getY() - 1, clip, pmin);
        List<BlockVector3> chests = null;
        for (String key : list.getKeys(false)) {
            ConfigurationSection m = list.getConfigurationSection(key);
            Material mat = m == null ? null : mat(m.getString("material"), null);
            if (mat == null || !mat.isBlock()) {
                plugin.getLogger().warning("markers.list." + key + ": material không hợp lệ, bỏ qua.");
                continue;
            }
            String where = m.getString("placement", "WALLS").toUpperCase();
            if (where.equals("CHEST")) {
                if (mat.createBlockData() instanceof Directional) {
                    plugin.getLogger().warning("markers.list." + key + ": CHEST chỉ dùng cho khối thường, bỏ qua.");
                    continue;
                }
                if (chests == null) chests = findChests(clip);
            }
            for (int i = 0, n = m.getInt("amount", 0); i < n; i++) {
                for (int attempt = 0; attempt < 20; attempt++) { // random spot may be taken by the schematic
                    boolean ok = mat == Material.KELP ? kelp(es, ctx) : put(es, pick(ctx, where, chests), mat);
                    if (ok) break;
                }
            }
        }
    }

    /** Picks an air cell next to a solid surface. f points away from that surface. */
    private Spot pick(Ctx c, String where, List<BlockVector3> chests) {
        Random r = c.rnd();
        Base b = c.b();
        int x = c.x0() + r.nextInt(b.sx);
        int y = c.y0() + r.nextInt(b.sy);
        int z = c.z0() + r.nextInt(b.sz);
        BlockFace f;
        switch (where) {
            case "FLOOR":
                y = c.y0();
                f = BlockFace.UP;
                break;
            case "CEILING":
                y = c.y1();
                f = BlockFace.DOWN;
                break;
            case "WALLS":
                switch (r.nextInt(4)) {
                    case 0:
                        x = c.x0();
                        f = BlockFace.EAST;
                        break;
                    case 1:
                        x = c.x1();
                        f = BlockFace.WEST;
                        break;
                    case 2:
                        z = c.z0();
                        f = BlockFace.SOUTH;
                        break;
                    default:
                        z = c.z1();
                        f = BlockFace.NORTH;
                }
                break;
            case "ROOF":
                return roof(c);
            case "CHEST":
                return nearChest(c, chests);
            default:
                return null;
        }
        return c.inSchem(x, y, z) ? null : new Spot(BlockVector3.at(x, y, z), f);
    }

    /** Cell just above the highest non-air block of a random column of the schematic. */
    private Spot roof(Ctx c) {
        Random r = c.rnd();
        int x = c.fx0() + r.nextInt(c.fx1() - c.fx0() + 1);
        int z = c.fz0() + r.nextInt(c.fz1() - c.fz0() + 1);
        BlockVector3 cmin = c.clip().getMinimumPoint();
        int cx = x - c.pmin().getX() + cmin.getX();
        int cz = z - c.pmin().getZ() + cmin.getZ();
        for (int cy = c.clip().getMaximumPoint().getY(); cy >= cmin.getY(); cy--) {
            if (isAir(c.clip().getBlock(BlockVector3.at(cx, cy, cz)))) continue;
            int y = c.pmin().getY() + cy - cmin.getY() + 1;
            return y <= c.y1() ? new Spot(BlockVector3.at(x, y, z), BlockFace.UP) : null;
        }
        return null;
    }

    private Spot nearChest(Ctx c, List<BlockVector3> chests) {
        if (chests == null || chests.isEmpty()) return null;
        Random r = c.rnd();
        BlockFace[] dirs = {BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
        BlockFace f = dirs[r.nextInt(dirs.length)];
        BlockVector3 n = chests.get(r.nextInt(chests.size())).add(f.getModX(), f.getModY(), f.getModZ());
        if (!c.clip().getRegion().contains(n) || !isAir(c.clip().getBlock(n))) return null;
        return new Spot(n.subtract(c.clip().getMinimumPoint()).add(c.pmin()), f);
    }

    /** Chest-like blocks of the schematic, in clipboard coordinates. */
    private List<BlockVector3> findChests(Clipboard clip) {
        List<BlockVector3> out = new ArrayList<>();
        for (BlockVector3 p : clip.getRegion()) {
            String id = clip.getBlock(p).getBlockType().getId();
            if (id.contains("chest") || id.contains("barrel") || id.contains("shulker_box")) out.add(p);
        }
        return out;
    }

    private boolean put(EditSession es, Spot s, Material m) throws Exception {
        if (s == null) return false;
        BlockData d = m.createBlockData();
        if (d instanceof Directional dir && dir.getFaces().contains(s.f())) dir.setFacing(s.f());
        es.setBlock(s.p(), BukkitAdapter.adapt(d));
        return true;
    }

    /** A small kelp column on the hole floor; walls keep its water inside so nothing floods or breaks. */
    private boolean kelp(EditSession es, Ctx c) throws Exception {
        FileConfiguration cfg = cfg();
        Base b = c.b();
        if (b.sx < 3 || b.sz < 3) return false;
        int x = c.x0() + 1 + c.rnd().nextInt(b.sx - 2);
        int z = c.z0() + 1 + c.rnd().nextInt(b.sz - 2);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (c.inSchem(x + dx, c.y0(), z + dz)) return false;
            }
        }
        int h = Math.max(1, Math.min(cfg.getInt("markers.kelp.height", 3), b.sy - 1));
        boolean protect = cfg.getBoolean("markers.kelp.protect", true);
        BlockState wall = state(mat(cfg.getString("markers.kelp.wall-material"), Material.DEEPSLATE_BRICKS));
        for (int dy = 0; dy < h; dy++) {
            es.setBlock(BlockVector3.at(x, c.y0() + dy, z), state(dy == h - 1 ? Material.KELP : Material.KELP_PLANT));
            if (!protect) continue;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                es.setBlock(BlockVector3.at(x + d[0], c.y0() + dy, z + d[1]), wall);
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- persistence

    private void load() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        nextId = y.getInt("next-id", 1);
        ConfigurationSection s = y.getConfigurationSection("bases");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            ConfigurationSection e = s.getConfigurationSection(k);
            if (e == null) continue;
            Base b = new Base(Integer.parseInt(k), e.getString("world"), e.getString("schematic"),
                    e.getInt("min-x"), e.getInt("min-y"), e.getInt("min-z"),
                    e.getInt("size-x"), e.getInt("size-y"), e.getInt("size-z"), e.getLong("seed"));
            b.revealed = e.getBoolean("revealed");
            bases.add(b);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("next-id", nextId);
        for (Base b : bases) {
            String p = "bases." + b.id + ".";
            y.set(p + "world", b.world);
            y.set(p + "schematic", b.schem);
            y.set(p + "min-x", b.minX);
            y.set(p + "min-y", b.minY);
            y.set(p + "min-z", b.minZ);
            y.set(p + "size-x", b.sx);
            y.set(p + "size-y", b.sy);
            y.set(p + "size-z", b.sz);
            y.set(p + "seed", b.seed);
            y.set(p + "revealed", b.revealed);
        }
        try {
            y.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Không lưu được bases.yml", e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static int between(int a, int b) {
        return ThreadLocalRandom.current().nextInt(Math.min(a, b), Math.max(a, b) + 1);
    }

    private static Material mat(String name, Material def) {
        Material m = name == null ? null : Material.matchMaterial(name);
        return m == null ? def : m;
    }

    private static BlockState state(Material m) {
        return BukkitAdapter.adapt(m.createBlockData());
    }

    private static CuboidRegion box(int x0, int y0, int z0, int x1, int y1, int z1) {
        return new CuboidRegion(BlockVector3.at(x0, y0, z0), BlockVector3.at(x1, y1, z1));
    }

    private static boolean isAir(BlockState s) {
        return s.getBlockType().getId().endsWith("air");
    }

    private static boolean hasClass(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
