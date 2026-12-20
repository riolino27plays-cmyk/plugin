package me.graveviewer;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Registro de una tumba: quién murió, dónde, cuándo y qué ítems tenía. */
public class GraveRecord {

    public final UUID id;
    public final UUID owner;
    public final String ownerName;
    public final String world;
    public final double x, y, z;
    public final long time;
    public final List<Entry> items = new ArrayList<>();

    public GraveRecord(UUID id, UUID owner, String ownerName, String world,
                       double x, double y, double z, long time) {
        this.id = id;
        this.owner = owner;
        this.ownerName = ownerName == null ? "?" : ownerName;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.time = time;
    }

    public int taken() {
        int n = 0;
        for (Entry e : items) if (e.takenBy != null) n++;
        return n;
    }

    public static class Entry {
        public final ItemStack item;
        public String takenBy;   // null = nadie lo ha tomado
        public long takenAt;

        public Entry(ItemStack item) {
            this.item = item;
        }
    }
}
