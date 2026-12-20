package me.graveviewer;

import org.bukkit.Location;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.List;

/** Holder propio para identificar nuestros menús (todos son solo lectura). */
public class GuiHolder implements InventoryHolder {

    public enum Type { LIST, DETAIL }

    public final Type type;
    public List<GraveRecord> graves;   // solo LIST
    public GraveRecord grave;          // solo DETAIL
    public GuiHolder parent;           // para el botón "volver"
    public Location origin;            // desde donde se hizo la búsqueda
    public double radius;
    public long millis;
    public int page = 0;
    public Inventory inv;

    public GuiHolder(Type type) {
        this.type = type;
    }

    @Override
    public Inventory getInventory() {
        return inv;
    }
}
