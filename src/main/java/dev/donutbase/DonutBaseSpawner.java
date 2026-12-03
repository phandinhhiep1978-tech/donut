package dev.donutbase;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class DonutBaseSpawner extends JavaPlugin implements TabExecutor {
    private BaseManager bases;
    private KitManager kits;
    private final Map<UUID, Long> kitUsed = new HashMap<>();

    @Override
    public void onEnable() {
        var pm = Bukkit.getPluginManager();
        if (pm.getPlugin("WorldEdit") == null && pm.getPlugin("FastAsyncWorldEdit") == null) {
            getLogger().severe("Thiếu WorldEdit hoặc FastAsyncWorldEdit, plugin sẽ tắt.");
            pm.disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        new File(getDataFolder(), "schematics").mkdirs();
        bases = new BaseManager(this);
        kits = new KitManager(this);
        getCommand("donutbase").setExecutor(this);
        getCommand("kit").setExecutor(this);
        bases.start();
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (cmd.getName().equalsIgnoreCase("kit")) {
            giveKit(s);
            return true;
        }
        String sub = a.length == 0 ? "" : a[0].toLowerCase();
        switch (sub) {
            case "spawn" -> spawn(s, a);
            case "reload" -> {
                reloadConfig();
                bases.onReload();
                s.sendMessage(ChatColor.GREEN + "Đã tải lại config và danh sách schematic ("
                        + bases.schematicNames().size() + " file).");
            }
            case "list" -> s.sendMessage(ChatColor.YELLOW + "Schematic: " + ChatColor.WHITE
                    + String.join(", ", bases.schematicNames()));
            case "bases" -> {
                s.sendMessage(ChatColor.YELLOW + "Các base đã spawn:");
                for (String line : bases.describeAll()) s.sendMessage(ChatColor.WHITE + line);
            }
            default -> s.sendMessage(ChatColor.RED + "Dùng: /donutbase <spawn [tên_file] [now] | reload | list | bases>");
        }
        return true;
    }

    private void spawn(CommandSender s, String[] a) {
        String file = null;
        boolean now = false;
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("now")) now = true;
            else file = a[i];
        }
        try {
            BaseManager.Base b = bases.spawn(file);
            s.sendMessage(ChatColor.GREEN + "Đã tạo base #" + b.id + " (" + b.schem + ") tại X=" + (int) b.cx()
                    + " Y=" + b.minY + " Z=" + (int) b.cz() + ", hố " + b.sx + "x" + b.sz + "x" + b.sy + ".");
            if (now) {
                bases.reveal(b);
                s.sendMessage(ChatColor.GRAY + "Đang cho base hiện ngay (cần vài giây để tải chunk).");
            } else {
                s.sendMessage(ChatColor.GRAY + "Base đang ẩn, sẽ hiện khi có người chơi xuống Y<="
                        + getConfig().getInt("reveal.trigger-y", 25) + " gần đó. Thêm 'now' để hiện ngay.");
            }
        } catch (Exception e) {
            s.sendMessage(ChatColor.RED + "Không spawn được: " + e.getMessage());
            getLogger().warning("spawn thất bại: " + e);
        }
    }

    private void giveKit(CommandSender s) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Chỉ người chơi mới dùng được /kit.");
            return;
        }
        long cd = getConfig().getLong("kit.cooldown-seconds", 0) * 1000L;
        long now = System.currentTimeMillis();
        Long last = kitUsed.get(p.getUniqueId());
        if (cd > 0 && !p.hasPermission("donutbase.admin") && last != null && now - last < cd) {
            p.sendMessage(ChatColor.RED + "Chờ " + ((cd - (now - last)) / 1000 + 1) + " giây nữa để dùng lại /kit.");
            return;
        }
        kitUsed.put(p.getUniqueId(), now);
        boolean dropped = false;
        for (ItemStack box : kits.build()) {
            for (ItemStack left : p.getInventory().addItem(box).values()) {
                p.getWorld().dropItem(p.getLocation(), left);
                dropped = true;
            }
        }
        p.sendMessage(ChatColor.GREEN + "Đã nhận kit raid base."
                + (dropped ? " Túi đầy nên một số hộp được thả dưới chân bạn." : ""));
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (!cmd.getName().equalsIgnoreCase("donutbase")) return out;
        if (a.length == 1) {
            for (String o : List.of("spawn", "reload", "list", "bases")) if (o.startsWith(a[0].toLowerCase())) out.add(o);
        } else if (a.length >= 2 && a[0].equalsIgnoreCase("spawn")) {
            out.add("now");
            out.addAll(bases.schematicNames());
            out.removeIf(o -> !o.toLowerCase().startsWith(a[a.length - 1].toLowerCase()));
        }
        return out;
    }
}
