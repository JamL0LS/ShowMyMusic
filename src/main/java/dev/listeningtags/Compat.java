package dev.listeningtags;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Server-side calls whose shape changes between Minecraft versions. Client ones live in ClientCompat. */
public final class Compat {
    private Compat() {}

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(ListeningTags.ID, path);
    }

    public static String name(ServerPlayer player) {
        return player.getName().getString();
    }

    public static MinecraftServer server(ServerPlayer player) {
        return player.level().getServer();
    }

    // NBT reads. 1.21.5 made the getters return Optional; these keep the old "missing means empty" behavior.
    public static String getString(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getStringOr(key, "");
        //#else
        return tag.getString(key);
        //#endif
    }

    public static long getLong(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getLongOr(key, 0L);
        //#else
        return tag.getLong(key);
        //#endif
    }

    public static int getInt(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getIntOr(key, 0);
        //#else
        return tag.getInt(key);
        //#endif
    }

    public static long[] getLongArray(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getLongArray(key).orElse(new long[0]);
        //#else
        return tag.getLongArray(key);
        //#endif
    }

    public static int[] getIntArray(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getIntArray(key).orElse(new int[0]);
        //#else
        return tag.getIntArray(key);
        //#endif
    }

    public static ListTag getStringList(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getListOrEmpty(key);
        //#else
        return tag.getList(key, net.minecraft.nbt.Tag.TAG_STRING);
        //#endif
    }

    public static ListTag getCompoundList(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getListOrEmpty(key);
        //#else
        return tag.getList(key, net.minecraft.nbt.Tag.TAG_COMPOUND);
        //#endif
    }

    public static CompoundTag getCompound(CompoundTag tag, String key) {
        //#if MC >= 1.21.5
        return tag.getCompoundOrEmpty(key);
        //#else
        return tag.getCompound(key);
        //#endif
    }

    public static String getString(ListTag list, int index) {
        //#if MC >= 1.21.5
        return list.getStringOr(index, "");
        //#else
        return list.getString(index);
        //#endif
    }

    public static CompoundTag getCompound(ListTag list, int index) {
        //#if MC >= 1.21.5
        return list.getCompoundOrEmpty(index);
        //#else
        return list.getCompound(index);
        //#endif
    }

    public static java.util.Set<String> keys(CompoundTag tag) {
        //#if MC >= 1.21.5
        return tag.keySet();
        //#else
        return tag.getAllKeys();
        //#endif
    }
}
