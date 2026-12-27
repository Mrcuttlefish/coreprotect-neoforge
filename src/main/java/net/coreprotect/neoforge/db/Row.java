package net.coreprotect.neoforge.db;

import net.minecraft.nbt.CompoundTag;

/** One pending insert. {@code values} follows the column order of {@link Table}; an NBT value is compressed on the database thread. */
public final class Row {

    public final Table table;
    public final Object[] values;

    public Row(Table table, Object... values) {
        this.table = table;
        this.values = values;
        if (values.length != table.columns.length) {
            throw new IllegalArgumentException(table + " needs " + table.columns.length + " values, got " + values.length);
        }
    }

    public Row meta(int index, CompoundTag tag) {
        values[index] = tag;
        return this;
    }
}
