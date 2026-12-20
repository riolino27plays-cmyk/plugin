package me.graveviewer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import com.artillexstudios.axgraves.api.events.GraveInteractEvent;
import com.artillexstudios.axgraves.api.events.GraveOpenEvent;
import com.artillexstudios.axgraves.api.events.GraveSpawnEvent;
import com.artillexstudios.axgraves.grave.Grave;
import com.artillexstudios.axgraves.grave.SpawnedGraves;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class GraveViewer extends JavaPlugin implements Listener, TabExecutor {

    private static final long RETENTION_MS = 30L * 24 * 60 * 60 * 1000; // 30 días
    private static final int PAGE_SIZE = 45;

    private final List<GraveRecord> records = new ArrayList<>(); // orden cronológico
    private boolean dirty = false;

    // ------------------------------------------------------------------ ciclo de vida

    @Override
    public void onEnable() {
        loadRecords();
        long cutoff = System.currentTimeMillis() - RETENTION_MS;
        if (records.removeIf(r -> r.time < cutoff)) dirty = true;

        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("tumbasradio");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(this, this::saveIfDirty, 600L, 600L);

        // AxGraves carga sus tumbas guardadas al arrancar; esperamos un poco y registramos las que falten
        Bukkit.getScheduler().runTaskLater(this, this::importExisting, 100L);
        getLogger().info("GraveViewer activo. Tumbas guardadas: " + records.size());
    }

    @Override
    public void onDisable() {
        saveIfDirty();
    }

    // ------------------------------------------------------------------ comando

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Solo jugadores.");
            return true;
        }
        if (args.length < 2) {
            p.sendMessage(c("§cUso: §f/" + label + " <radio> <tiempo>  §7(ej: /" + label + " 30 2h)"));
            p.sendMessage(c("§7Tiempo: §fs, m, h, d §7(ej: 30m, 2h, 1d, 1h30m). Sin letra = minutos."));
            return true;
        }

        double radius;
        try {
            radius = Double.parseDouble(args[0]);
        } catch (NumberFormatException ex) {
            p.sendMessage(c("§cEl radio debe ser un número."));
            return true;
        }
        if (radius <= 0 || radius > 5000) {
            p.sendMessage(c("§cEl radio debe estar entre 1 y 5000."));
            return true;
        }

        long millis = parseTime(args[1]);
        if (millis <= 0) {
            p.sendMessage(c("§cTiempo inválido. Usa por ejemplo: 30m, 2h, 1d, 1h30m."));
            return true;
        }

        Location origin = p.getLocation();
        long now = System.currentTimeMillis();
        double r2 = radius * radius;
        List<GraveRecord> found = new ArrayList<>();
        for (GraveRecord r : records) {
            if (!r.world.equals(origin.getWorld().getName())) continue;
            if (now - r.time > millis) continue;
            double dx = r.x - origin.getX(), dy = r.y - origin.getY(), dz = r.z - origin.getZ();
            if (dx * dx + dy * dy + dz * dz <= r2) found.add(r);
        }
        found.sort(Comparator.comparingLong((GraveRecord r) -> r.time).reversed());

        if (found.isEmpty()) {
            p.sendMessage(c("§eNo hay tumbas en " + (int) radius + " bloques en los últimos " + fmt(millis) + "."));
            return true;
        }

        GuiHolder h = new GuiHolder(GuiHolder.Type.LIST);
        h.graves = found;
        h.origin = origin;
        h.radius = radius;
        h.millis = millis;
        h.inv = Bukkit.createInventory(h, 54, c("§8Tumbas: " + (int) radius + "m / " + fmt(millis)));
        render(h);
        p.openInventory(h.inv);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] args) {
        if (args.length == 1) return filter(List.of("10", "25", "50", "100", "250"), args[0]);
        if (args.length == 2) return filter(List.of("10m", "30m", "1h", "6h", "12h", "1d", "7d"), args[1]);
        return List.of();
    }

    private static List<String> filter(List<String> opts, String start) {
        List<String> out = new ArrayList<>();
        for (String o : opts) if (o.startsWith(start.toLowerCase())) out.add(o);
        return out;
    }

    // ------------------------------------------------------------------ integración con AxGraves

    private static final UUID NIL = new UUID(0L, 0L);

    private static Grave graveOfInventory(Inventory inv) {
        for (Grave g : SpawnedGraves.getGraves()) {
            if (g.getGui() == inv) return g;
        }
        return null;
    }

    /** Una tumba de AxGraves se identifica por dueño + fecha de creación (AxGraves guarda ambas en data.json). */
    private GraveRecord recordOf(Grave g) {
        OfflinePlayer op = g.getPlayer();
        UUID owner = op != null ? op.getUniqueId() : NIL;
        long t = g.getSpawned();
        for (int i = records.size() - 1; i >= 0; i--) {
            GraveRecord r = records.get(i);
            if (r.time == t && r.owner.equals(owner)) return r;
        }
        return null;
    }

    private GraveRecord addRecord(Grave g) {
        Location l = g.getLocation();
        if (l == null || l.getWorld() == null || g.getGui() == null) return null;
        OfflinePlayer op = g.getPlayer();
        UUID owner = op != null ? op.getUniqueId() : NIL;
        String name = g.getPlayerName();
        if (name == null || name.isBlank()) name = (op != null && op.getName() != null) ? op.getName() : "???";
        long t = g.getSpawned() > 0 ? g.getSpawned() : System.currentTimeMillis();

        GraveRecord r = new GraveRecord(UUID.randomUUID(), owner, name, l.getWorld().getName(),
                l.getX(), l.getY(), l.getZ(), t);
        for (ItemStack i : g.getGui().getContents()) {
            if (i != null && !i.getType().isAir()) r.items.add(new GraveRecord.Entry(i.clone()));
        }
        records.add(r);
        records.sort(Comparator.comparingLong(x -> x.time));
        dirty = true;
        return r;
    }

    /** Registra tumbas que ya existían antes de instalar este plugin. */
    private void importExisting() {
        int n = 0;
        for (Grave g : SpawnedGraves.getGraves()) {
            if (recordOf(g) == null && addRecord(g) != null) n++;
        }
        if (n > 0) getLogger().info("Importadas " + n + " tumbas ya existentes de AxGraves.");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGraveSpawn(GraveSpawnEvent e) {
        Grave g = e.getGrave();
        Bukkit.getScheduler().runTask(this, () -> {
            if (recordOf(g) == null) addRecord(g);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGraveInteract(GraveInteractEvent e) {
        scheduleSync(e.getGrave(), e.getOpener(), 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGraveOpen(GraveOpenEvent e) {
        scheduleSync(e.getGrave(), e.getOpener(), 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGraveClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getType() != InventoryType.CHEST || top.getLocation() != null) return;
        if (top.getHolder() instanceof GuiHolder) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Grave g = graveOfInventory(top);
        if (g != null) scheduleSync(g, p, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGraveClose(InventoryCloseEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (top.getType() != InventoryType.CHEST || top.getLocation() != null) return;
        if (top.getHolder() instanceof GuiHolder) return;
        if (!(e.getPlayer() instanceof Player p)) return;
        Grave g = graveOfInventory(top);
        if (g != null) scheduleSync(g, p, 1L);
    }

    private void scheduleSync(Grave g, Player who, long delay) {
        if (g == null || who == null) return;
        Bukkit.getScheduler().runTaskLater(this, () -> syncTaken(g, who), delay);
    }

    /**
     * Compara lo que queda en el inventario real de la tumba con lo que tenía al crearse:
     * todo ítem que ya no está se atribuye al jugador que acaba de interactuar con ella.
     */
    private void syncTaken(Grave g, Player who) {
        GraveRecord r = recordOf(g);
        if (r == null || g.getGui() == null) return;

        List<ItemStack> pool = new ArrayList<>();
        for (ItemStack i : g.getGui().getContents()) {
            if (i != null && !i.getType().isAir()) pool.add(i);
        }
        int[] left = new int[pool.size()];
        for (int i = 0; i < left.length; i++) left[i] = pool.get(i).getAmount();

        long now = System.currentTimeMillis();
        for (GraveRecord.Entry en : r.items) {
            if (en.takenBy != null) continue;
            int need = en.item.getAmount();
            for (int i = 0; i < left.length && need > 0; i++) {
                if (left[i] > 0 && pool.get(i).isSimilar(en.item)) {
                    int t = Math.min(need, left[i]);
                    left[i] -= t;
                    need -= t;
                }
            }
            if (need > 0) { // no está (completo) en la tumba -> alguien lo sacó
                en.takenBy = who.getName();
                en.takenAt = now;
                dirty = true;
            }
        }
    }

    // ------------------------------------------------------------------ menús (solo lectura)

    @EventHandler
    public void onGuiClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof GuiHolder h)) return;
        e.setCancelled(true); // nada se puede agarrar ni mover
        if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;

        int slot = e.getSlot();
        boolean hasNext = (h.page + 1) * PAGE_SIZE < (h.type == GuiHolder.Type.LIST ? h.graves.size() : h.grave.items.size());

        if (slot == 45 && h.page > 0) {
            h.page--;
            render(h);
        } else if (slot == 53 && hasNext) {
            h.page++;
            render(h);
        } else if (slot == 49 && h.type == GuiHolder.Type.DETAIL && h.parent != null) {
            render(h.parent);
            p.openInventory(h.parent.inv);
        } else if (slot == 49 && h.type == GuiHolder.Type.LIST) {
            p.closeInventory();
        } else if (slot < PAGE_SIZE && h.type == GuiHolder.Type.LIST) {
            int idx = h.page * PAGE_SIZE + slot;
            if (idx >= h.graves.size()) return;
            GraveRecord g = h.graves.get(idx);
            if (e.isRightClick()) {
                if (!p.hasPermission("graveviewer.teleport")) return;
                World w = Bukkit.getWorld(g.world);
                if (w == null) {
                    p.sendMessage(c("§cEse mundo no está cargado."));
                    return;
                }
                p.closeInventory();
                p.teleportAsync(new Location(w, g.x, g.y, g.z));
            } else {
                GuiHolder d = new GuiHolder(GuiHolder.Type.DETAIL);
                d.grave = g;
                d.parent = h;
                d.inv = Bukkit.createInventory(d, 54, c("§8Tumba de " + g.ownerName));
                render(d);
                p.openInventory(d.inv);
            }
        }
    }

    @EventHandler
    public void onGuiDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof GuiHolder) e.setCancelled(true);
    }

    private void render(GuiHolder h) {
        Inventory inv = h.inv;
        inv.clear();
        long now = System.currentTimeMillis();
        int total = h.type == GuiHolder.Type.LIST ? h.graves.size() : h.grave.items.size();
        int start = h.page * PAGE_SIZE;

        for (int i = 0; i < PAGE_SIZE && start + i < total; i++) {
            if (h.type == GuiHolder.Type.LIST) {
                inv.setItem(i, graveIcon(h, h.graves.get(start + i), now));
            } else {
                inv.setItem(i, detailItem(h.grave.items.get(start + i), now));
            }
        }

        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 45; i < 54; i++) inv.setItem(i, filler);
        if (h.page > 0) inv.setItem(45, named(Material.ARROW, "§ePágina anterior"));
        if ((h.page + 1) * PAGE_SIZE < total) inv.setItem(53, named(Material.ARROW, "§ePágina siguiente"));
        inv.setItem(49, named(h.type == GuiHolder.Type.DETAIL ? Material.BARRIER : Material.OAK_DOOR,
                h.type == GuiHolder.Type.DETAIL ? "§cVolver" : "§cCerrar"));
    }

    private ItemStack graveIcon(GuiHolder h, GraveRecord g, long now) {
        int taken = g.taken();
        Material m = taken == 0 ? Material.CHEST : (taken >= g.items.size() ? Material.ENDER_CHEST : Material.TRAPPED_CHEST);
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c("§6Tumba de §e" + g.ownerName));
        double dist = h.origin.distance(new Location(h.origin.getWorld(), g.x, g.y, g.z));
        List<Component> lore = new ArrayList<>();
        lore.add(c("§7Hace: §f" + fmt(now - g.time)));
        lore.add(c("§7Mundo: §f" + g.world));
        lore.add(c("§7Coords: §f" + (int) g.x + ", " + (int) g.y + ", " + (int) g.z + " §8(" + (int) dist + "m)"));
        lore.add(c("§7Ítems: §f" + g.items.size() + " §8| §cTomados: §f" + taken + " §8| §aDejados: §f" + (g.items.size() - taken)));
        lore.add(c(""));
        lore.add(c("§eClic izquierdo: §7ver ítems y quién los sacó"));
        lore.add(c("§eClic derecho: §7teletransportarte"));
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    private ItemStack detailItem(GraveRecord.Entry en, long now) {
        ItemStack it = en.item.clone();
        ItemMeta meta = it.getItemMeta();
        if (meta == null) return it;
        List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(Objects.requireNonNull(meta.lore()));
        lore.add(c(""));
        lore.add(c("§8§m------------------"));
        if (en.takenBy != null) {
            lore.add(c("§cTomado por: §f" + en.takenBy));
            lore.add(c("§7Hace: §f" + fmt(now - en.takenAt)));
        } else {
            lore.add(c("§aNadie lo ha tomado todavía"));
        }
        meta.lore(lore);
        it.setItemMeta(meta);
        return it;
    }

    private static ItemStack named(Material m, String name) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c(name));
        it.setItemMeta(meta);
        return it;
    }

    // ------------------------------------------------------------------ utilidades

    private static Component c(String legacy) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy)
                .decoration(TextDecoration.ITALIC, false);
    }

    private static long parseTime(String s) {
        s = s.toLowerCase().trim();
        if (s.matches("\\d+")) return Long.parseLong(s) * 60_000L; // sin letra = minutos
        if (!s.matches("(\\d+[smhd])+")) return -1;
        Matcher m = Pattern.compile("(\\d+)([smhd])").matcher(s);
        long total = 0;
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "s" -> n * 1000L;
                case "m" -> n * 60_000L;
                case "h" -> n * 3_600_000L;
                default -> n * 86_400_000L;
            };
        }
        return total;
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long d = s / 86400, hh = (s % 86400) / 3600, m = (s % 3600) / 60, sec = s % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) sb.append(d).append("d ");
        if (hh > 0) sb.append(hh).append("h ");
        if (m > 0) sb.append(m).append("m ");
        if (sb.isEmpty() || (d == 0 && hh == 0 && m == 0)) sb.append(sec).append("s");
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ persistencia

    private File dataFile() {
        return new File(getDataFolder(), "graves.yml");
    }

    private void loadRecords() {
        File f = dataFile();
        if (!f.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        ConfigurationSection root = y.getConfigurationSection("graves");
        if (root == null) return;
        for (String key : root.getKeys(false)) {
            ConfigurationSection g = root.getConfigurationSection(key);
            if (g == null) continue;
            try {
                GraveRecord r = new GraveRecord(UUID.fromString(key), UUID.fromString(g.getString("owner", "")),
                        g.getString("ownerName"), g.getString("world", ""),
                        g.getDouble("x"), g.getDouble("y"), g.getDouble("z"), g.getLong("time"));
                ConfigurationSection its = g.getConfigurationSection("items");
                if (its != null) {
                    for (String k : its.getKeys(false)) {
                        ConfigurationSection s = its.getConfigurationSection(k);
                        if (s == null) continue;
                        ItemStack item = s.getItemStack("item");
                        if (item == null) continue;
                        GraveRecord.Entry en = new GraveRecord.Entry(item);
                        en.takenBy = s.getString("takenBy");
                        en.takenAt = s.getLong("takenAt");
                        r.items.add(en);
                    }
                }
                records.add(r);
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Registro inválido omitido: " + key);
            }
        }
        records.sort(Comparator.comparingLong(r -> r.time));
    }

    private void saveIfDirty() {
        if (!dirty) return;
        dirty = false;
        YamlConfiguration y = new YamlConfiguration();
        for (GraveRecord r : records) {
            String p = "graves." + r.id;
            y.set(p + ".owner", r.owner.toString());
            y.set(p + ".ownerName", r.ownerName);
            y.set(p + ".world", r.world);
            y.set(p + ".x", r.x);
            y.set(p + ".y", r.y);
            y.set(p + ".z", r.z);
            y.set(p + ".time", r.time);
            int i = 0;
            for (GraveRecord.Entry en : r.items) {
                String ip = p + ".items." + (i++);
                y.set(ip + ".item", en.item);
                y.set(ip + ".takenBy", en.takenBy);
                y.set(ip + ".takenAt", en.takenAt);
            }
        }
        try {
            getDataFolder().mkdirs();
            y.save(dataFile());
        } catch (IOException ex) {
            getLogger().severe("No se pudo guardar graves.yml: " + ex.getMessage());
            dirty = true;
        }
    }
}
