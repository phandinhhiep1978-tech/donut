package dev.donutbase;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.ShulkerBox;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Builds the shulker boxes of /kit from config.yml (read on every call, so /donutbase reload applies). */
final class KitManager {
    private final DonutBaseSpawner plugin;

    KitManager(DonutBaseSpawner plugin) {
        this.plugin = plugin;
    }

    List<ItemStack> build() {
        List<ItemStack> out = new ArrayList<>();
        ConfigurationSection boxes = plugin.getConfig().getConfigurationSection("kit.boxes");
        if (boxes == null) return out;
        for (String key : boxes.getKeys(false)) {
            ConfigurationSection s = boxes.getConfigurationSection(key);
            if (s == null) continue;
            Material m = Material.matchMaterial(s.getString("color", "PURPLE") + "_SHULKER_BOX");
            ItemStack box = new ItemStack(m == null ? Material.SHULKER_BOX : m);
            BlockStateMeta meta = (BlockStateMeta) box.getItemMeta();
            ShulkerBox sb = (ShulkerBox) meta.getBlockState();
            for (String line : s.getStringList("items")) {
                for (ItemStack it : parse(line)) {
                    if (!sb.getInventory().addItem(it).isEmpty()) {
                        plugin.getLogger().warning("Hộp '" + key + "' đầy 27 ô, bỏ qua: " + line);
                    }
                }
            }
            meta.setBlockState(sb);
            meta.setDisplayName(ChatColor.translateAlternateColorCodes('&', s.getString("name", key)));
            box.setItemMeta(meta);
            out.add(box);
        }
        return out;
    }

    /** "MATERIAL AMOUNT [ENCHANT:LEVEL ...] [potion=id]" -> one or more stacks. */
    private List<ItemStack> parse(String line) {
        List<ItemStack> out = new ArrayList<>();
        String[] t = line.trim().split("\\s+");
        Material m = Material.matchMaterial(t[0]);
        if (m == null || !m.isItem()) {
            plugin.getLogger().warning("Item không hợp lệ trong config: " + line);
            return out;
        }
        int amount = 1;
        if (t.length > 1) {
            try {
                amount = Integer.parseInt(t[1]);
            } catch (NumberFormatException e) {
                plugin.getLogger().warning("Số lượng không hợp lệ: " + line);
                return out;
            }
        }
        String potion = null;
        Map<Enchantment, Integer> ench = new HashMap<>();
        for (int i = 2; i < t.length; i++) {
            if (t[i].startsWith("potion=")) {
                potion = t[i].substring(7).toLowerCase();
                continue;
            }
            String[] e = t[i].split(":");
            Enchantment en = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(e[0].toLowerCase()));
            try {
                if (en == null || e.length < 2) throw new NumberFormatException();
                ench.put(en, Integer.parseInt(e[1]));
            } catch (NumberFormatException ex) {
                plugin.getLogger().warning("Enchant không hợp lệ '" + t[i] + "' trong: " + line);
            }
        }
        for (int left = amount; left > 0; ) {
            int n = Math.min(left, m.getMaxStackSize());
            left -= n;
            ItemStack s = potion == null ? new ItemStack(m) : potionStack(m, potion);
            s.setAmount(n);
            if (!ench.isEmpty()) {
                ItemMeta im = s.getItemMeta();
                ench.forEach((k, v) -> im.addEnchant(k, v, true));
                s.setItemMeta(im);
            }
            out.add(s);
        }
        return out;
    }

    private ItemStack potionStack(Material m, String potion) {
        try {
            return Bukkit.getItemFactory().createItemStack("minecraft:" + m.getKey().getKey()
                    + "[potion_contents={potion:\"minecraft:" + potion + "\"}]");
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Không tạo được thuốc '" + potion + "': " + e.getMessage());
            return new ItemStack(m);
        }
    }
}
