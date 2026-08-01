package io.github.huoyucat.distributedsky.minecraft;

import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Strict, side-neutral decoder for the canonical player payload. Both Central
 * and Worker use this class so an accepted payload has identical field, item,
 * range and hash validation on each side.
 */
public final class PlayerStateCodec {
    private static final int FORMAT_VERSION = 1;
    private static final Set<String> ROOT_FIELDS = Set.of(
            "formatVersion", "playerId", "playerName", "transform",
            "abilities", "vitals", "inventory", "effects", "menu");
    private static final Set<String> EFFECT_FIELDS = Set.of(
            "id", "duration", "amplifier", "ambient", "visible", "showIcon");

    private PlayerStateCodec() {
    }

    public static EncodedPlayerState encode(
            MinecraftServer server,
            ServerPlayer player,
            UUID menuSessionId) throws IOException {
        return encodeAt(
                server,
                player,
                menuSessionId,
                player.getX(),
                player.getY(),
                player.getZ(),
                player.getYRot(),
                player.getXRot());
    }

    /**
     * Encodes the current player with an authoritative transfer destination.
     * Inventory, abilities and vitals come from the player, while the supplied
     * transform lets Central acquire a target Worker without first moving the
     * real network-facing player through an unloaded frozen halo.
     */
    public static EncodedPlayerState encodeAt(
            MinecraftServer server,
            ServerPlayer player,
            UUID menuSessionId,
            double x,
            double y,
            double z,
            float yaw,
            float pitch) throws IOException {
        CompoundTag root = new CompoundTag();
        root.putInt("formatVersion", FORMAT_VERSION);
        root.putString("playerId", player.getUUID().toString());
        root.putString("playerName", player.getGameProfile().name());

        CompoundTag transform = new CompoundTag();
        transform.putDouble("x", x);
        transform.putDouble("y", y);
        transform.putDouble("z", z);
        transform.putFloat("yaw", yaw);
        transform.putFloat("pitch", pitch);
        Vec3 velocity = player.getDeltaMovement();
        transform.putDouble("velocityX", velocity.x());
        transform.putDouble("velocityY", velocity.y());
        transform.putDouble("velocityZ", velocity.z());
        transform.putString("pose", player.getPose().getSerializedName());
        transform.putBoolean("onGround", player.onGround());
        transform.putBoolean("sprinting", player.isSprinting());
        transform.putBoolean("shiftKeyDown", player.isShiftKeyDown());
        root.put("transform", transform);

        Abilities abilities = player.getAbilities();
        CompoundTag abilityState = new CompoundTag();
        abilityState.putBoolean("invulnerable", abilities.invulnerable);
        abilityState.putBoolean("flying", abilities.flying);
        abilityState.putBoolean("mayfly", abilities.mayfly);
        abilityState.putBoolean("instabuild", abilities.instabuild);
        abilityState.putBoolean("mayBuild", abilities.mayBuild);
        abilityState.putFloat("flyingSpeed", abilities.getFlyingSpeed());
        abilityState.putFloat("walkingSpeed", abilities.getWalkingSpeed());
        root.put("abilities", abilityState);

        FoodData food = player.getFoodData();
        CompoundTag vitals = new CompoundTag();
        vitals.putFloat("health", player.getHealth());
        vitals.putFloat("absorption", player.getAbsorptionAmount());
        vitals.putInt("food", food.getFoodLevel());
        vitals.putFloat("saturation", food.getSaturationLevel());
        vitals.putInt("air", player.getAirSupply());
        vitals.putInt("experienceLevel", player.experienceLevel);
        vitals.putInt("totalExperience", player.totalExperience);
        vitals.putFloat("experienceProgress", player.experienceProgress);
        root.put("vitals", vitals);

        RegistryOps<Tag> registryOps =
                RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
        Inventory inventory = player.getInventory();
        CompoundTag inventoryState = new CompoundTag();
        inventoryState.putInt("selectedSlot", inventory.getSelectedSlot());
        inventoryState.put(
                "items",
                encodeItems(
                        inventory.getContainerSize(),
                        inventory::getItem,
                        registryOps));
        root.put("inventory", inventoryState);

        List<MobEffectInstance> effects =
                new ArrayList<>(player.getActiveEffects());
        effects.sort(Comparator
                .comparing((MobEffectInstance effect) ->
                        effect.getEffect().getRegisteredName())
                .thenComparingInt(MobEffectInstance::getAmplifier)
                .thenComparingInt(MobEffectInstance::getDuration));
        ListTag encodedEffects = new ListTag();
        for (MobEffectInstance effect : effects) {
            CompoundTag value = new CompoundTag();
            value.putString("id", effect.getEffect().getRegisteredName());
            value.putInt("duration", effect.getDuration());
            value.putInt("amplifier", effect.getAmplifier());
            value.putBoolean("ambient", effect.isAmbient());
            value.putBoolean("visible", effect.isVisible());
            value.putBoolean("showIcon", effect.showIcon());
            encodedEffects.add(value);
        }
        root.put("effects", encodedEffects);

        AbstractContainerMenu menu = player.containerMenu;
        CompoundTag menuState = new CompoundTag();
        menuState.putString("sessionId", menuSessionId.toString());
        menuState.putString("type", stableMenuType(player, menu));
        menuState.putInt("stateId", menu.getStateId());
        menuState.put(
                "slots",
                encodeItems(
                        menu.getItems().size(),
                        menu.getItems()::get,
                        registryOps));
        menuState.put("cursor", encodeItem(menu.getCarried(), registryOps));
        root.put("menu", menuState);

        byte[] payload = CanonicalNbt.encodePayload(root);
        return new EncodedPlayerState(
                payload,
                CanonicalNbt.stateHash(root),
                SnapshotHash.sha256(payload));
    }

    public static EncodedPlayerState relocate(
            UUID expectedPlayerId,
            byte[] payload,
            String expectedStateHash,
            double x,
            double y,
            double z,
            float yaw,
            float pitch) throws ProtocolException {
        try {
            CompoundTag root = CanonicalNbt.decodePayload(payload);
            if (!root.keySet().equals(ROOT_FIELDS)
                    || !expectedStateHash.equals(
                    CanonicalNbt.stateHash(root))
                    || !expectedPlayerId.equals(UUID.fromString(
                    root.getStringOr("playerId", "")))) {
                throw new ProtocolException(
                        "Cannot relocate an unverified player payload");
            }
            CompoundTag transform =
                    root.getCompoundOrEmpty("transform").copy();
            transform.putDouble("x", finite(x, "x"));
            transform.putDouble("y", finite(y, "y"));
            transform.putDouble("z", finite(z, "z"));
            transform.putFloat("yaw", finite(yaw, "yaw"));
            transform.putFloat("pitch", finite(pitch, "pitch"));
            transform.putDouble("velocityX", 0.0D);
            transform.putDouble("velocityY", 0.0D);
            transform.putDouble("velocityZ", 0.0D);
            root.put("transform", transform);
            byte[] relocated = CanonicalNbt.encodePayload(root);
            return new EncodedPlayerState(
                    relocated,
                    CanonicalNbt.stateHash(root),
                    SnapshotHash.sha256(relocated));
        } catch (ProtocolException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new ProtocolException(
                    "Could not relocate canonical player payload",
                    exception);
        }
    }

    public static DecodedPlayerState decode(
            MinecraftServer server,
            UUID expectedPlayerId,
            byte[] payload,
            String expectedStateHash) throws ProtocolException {
        try {
            CompoundTag root = CanonicalNbt.decodePayload(payload);
            if (!root.keySet().equals(ROOT_FIELDS)
                    || root.getIntOr("formatVersion", -1) != FORMAT_VERSION
                    || !expectedStateHash.equals(CanonicalNbt.stateHash(root))) {
                throw new ProtocolException(
                        "Player state payload schema/hash mismatch");
            }
            UUID playerId = UUID.fromString(
                    root.getStringOr("playerId", ""));
            if (!expectedPlayerId.equals(playerId)) {
                throw new ProtocolException(
                        "Player state payload UUID mismatch");
            }

            CompoundTag transform = root.getCompoundOrEmpty("transform");
            CompoundTag abilities = root.getCompoundOrEmpty("abilities");
            CompoundTag vitals = root.getCompoundOrEmpty("vitals");
            CompoundTag inventory = root.getCompoundOrEmpty("inventory");
            CompoundTag menu = root.getCompoundOrEmpty("menu");
            ListTag effects = root.getListOrEmpty("effects");
            List<MobEffectInstance> decodedEffects =
                    decodeEffects(effects);

            Pose pose = java.util.Arrays.stream(Pose.values())
                    .filter(value -> value.getSerializedName().equals(
                            transform.getStringOr("pose", "")))
                    .findFirst()
                    .orElseThrow(() -> new ProtocolException(
                            "Unknown player pose"));
            List<ItemStack> inventoryItems = decodeItems(
                    server,
                    inventory.getListOrEmpty("items"),
                    Inventory.SLOT_SADDLE + 1);
            List<ItemStack> menuItems = decodeItems(
                    server,
                    menu.getListOrEmpty("slots"),
                    -1);
            Tag cursorTag = menu.get("cursor");
            if (cursorTag == null) {
                throw new ProtocolException(
                        "Player menu omitted cursor stack");
            }
            RegistryOps<Tag> ops =
                    RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
            ItemStack cursor = ItemStack.OPTIONAL_CODEC
                    .parse(ops, cursorTag)
                    .getOrThrow();
            DecodedPlayerState state = new DecodedPlayerState(
                    playerId,
                    root.getStringOr("playerName", ""),
                    finite(transform.getDoubleOr("x", Double.NaN), "x"),
                    finite(transform.getDoubleOr("y", Double.NaN), "y"),
                    finite(transform.getDoubleOr("z", Double.NaN), "z"),
                    finite(transform.getFloatOr("yaw", Float.NaN), "yaw"),
                    finite(transform.getFloatOr("pitch", Float.NaN), "pitch"),
                    new Vec3(
                            finite(transform.getDoubleOr(
                                    "velocityX", Double.NaN), "velocityX"),
                            finite(transform.getDoubleOr(
                                    "velocityY", Double.NaN), "velocityY"),
                            finite(transform.getDoubleOr(
                                    "velocityZ", Double.NaN), "velocityZ")),
                    pose,
                    transform.getBooleanOr("onGround", false),
                    transform.getBooleanOr("sprinting", false),
                    transform.getBooleanOr("shiftKeyDown", false),
                    abilities.getBooleanOr("invulnerable", false),
                    abilities.getBooleanOr("flying", false),
                    abilities.getBooleanOr("mayfly", false),
                    abilities.getBooleanOr("instabuild", false),
                    abilities.getBooleanOr("mayBuild", false),
                    finite(abilities.getFloatOr(
                            "flyingSpeed", Float.NaN), "flyingSpeed"),
                    finite(abilities.getFloatOr(
                            "walkingSpeed", Float.NaN), "walkingSpeed"),
                    finite(vitals.getFloatOr(
                            "health", Float.NaN), "health"),
                    finite(vitals.getFloatOr(
                            "absorption", Float.NaN), "absorption"),
                    vitals.getIntOr("food", -1),
                    finite(vitals.getFloatOr(
                            "saturation", Float.NaN), "saturation"),
                    vitals.getIntOr("air", Integer.MIN_VALUE),
                    vitals.getIntOr("experienceLevel", -1),
                    vitals.getIntOr("totalExperience", -1),
                    finite(vitals.getFloatOr(
                            "experienceProgress", Float.NaN),
                            "experienceProgress"),
                    inventory.getIntOr("selectedSlot", -1),
                    inventoryItems,
                    decodedEffects,
                    UUID.fromString(menu.getStringOr("sessionId", "")),
                    menu.getStringOr("type", ""),
                    menu.getIntOr("stateId", -1),
                    menuItems,
                    cursor);
            state.validate();
            return state;
        } catch (ProtocolException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new ProtocolException(
                    "Invalid canonical player state payload", exception);
        }
    }

    private static List<MobEffectInstance> decodeEffects(ListTag effects)
            throws ProtocolException {
        List<MobEffectInstance> result =
                new ArrayList<>(effects.size());
        for (int index = 0; index < effects.size(); index++) {
            CompoundTag effect = effects.getCompoundOrEmpty(index);
            if (!effect.keySet().equals(EFFECT_FIELDS)
                    || effect.getStringOr("id", "").isBlank()
                    || effect.getIntOr("duration", -2) < -1
                    || effect.getIntOr("amplifier", -1) < 0) {
                throw new ProtocolException(
                        "Invalid canonical player effect");
            }
            Identifier id = Identifier.tryParse(
                    effect.getStringOr("id", ""));
            if (id == null) {
                throw new ProtocolException(
                        "Invalid canonical player effect id");
            }
            var holder = BuiltInRegistries.MOB_EFFECT.get(id)
                    .orElseThrow(() -> new ProtocolException(
                            "Unknown canonical player effect: " + id));
            result.add(new MobEffectInstance(
                    holder,
                    effect.getIntOr("duration", -2),
                    effect.getIntOr("amplifier", -1),
                    effect.getBooleanOr("ambient", false),
                    effect.getBooleanOr("visible", false),
                    effect.getBooleanOr("showIcon", false)));
        }
        return List.copyOf(result);
    }

    private static List<ItemStack> decodeItems(
            MinecraftServer server,
            ListTag list,
            int expectedSize) throws ProtocolException {
        if (expectedSize >= 0 && list.size() != expectedSize) {
            throw new ProtocolException(
                    "Player item list has unexpected length");
        }
        RegistryOps<Tag> ops =
                RegistryOps.create(NbtOps.INSTANCE, server.registryAccess());
        int size = expectedSize >= 0 ? expectedSize : list.size();
        List<ItemStack> result = new ArrayList<>(
                java.util.Collections.nCopies(size, ItemStack.EMPTY));
        Set<Integer> seen = new HashSet<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompoundOrEmpty(index);
            int slot = entry.getIntOr("slot", -1);
            Tag stackTag = entry.get("stack");
            if (slot < 0 || slot >= size || !seen.add(slot)
                    || stackTag == null) {
                throw new ProtocolException(
                        "Invalid or duplicate player item slot");
            }
            try {
                result.set(
                        slot,
                        ItemStack.OPTIONAL_CODEC.parse(ops, stackTag)
                                .getOrThrow());
            } catch (RuntimeException exception) {
                throw new ProtocolException(
                        "Invalid ItemStack in player state", exception);
            }
        }
        return result;
    }

    private static ListTag encodeItems(
            int size,
            java.util.function.IntFunction<ItemStack> itemAt,
            RegistryOps<Tag> registryOps) {
        ListTag items = new ListTag();
        for (int slot = 0; slot < size; slot++) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("slot", slot);
            entry.put(
                    "stack",
                    encodeItem(itemAt.apply(slot), registryOps));
            items.add(entry);
        }
        return items;
    }

    private static Tag encodeItem(
            ItemStack stack, RegistryOps<Tag> registryOps) {
        return ItemStack.OPTIONAL_CODEC
                .encodeStart(registryOps, stack)
                .getOrThrow();
    }

    private static String stableMenuType(
            ServerPlayer player, AbstractContainerMenu menu) {
        if (menu == player.inventoryMenu || menu.getType() == null) {
            return "minecraft:inventory";
        }
        Identifier identifier =
                BuiltInRegistries.MENU.getKey(menu.getType());
        if (identifier == null) {
            throw new IllegalStateException(
                    "Player opened an unregistered menu type");
        }
        return identifier.toString();
    }

    private static double finite(double value, String field)
            throws ProtocolException {
        if (!Double.isFinite(value)) {
            throw new ProtocolException(
                    "Non-finite player state field: " + field);
        }
        return value;
    }

    private static float finite(float value, String field)
            throws ProtocolException {
        if (!Float.isFinite(value)) {
            throw new ProtocolException(
                    "Non-finite player state field: " + field);
        }
        return value;
    }

    public record EncodedPlayerState(
            byte[] payload,
            String stateHash,
            String payloadHash
    ) {
        public EncodedPlayerState {
            payload = payload.clone();
            if (!io.github.huoyucat.distributedsky.common.SnapshotHash
                    .isSha256(stateHash)
                    || !io.github.huoyucat.distributedsky.common.SnapshotHash
                    .isSha256(payloadHash)
                    || !SnapshotHash.sha256(payload).equals(payloadHash)) {
                throw new IllegalArgumentException(
                        "Encoded player hashes do not match payload");
            }
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    public record DecodedPlayerState(
            UUID playerId,
            String playerName,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            Vec3 velocity,
            Pose pose,
            boolean onGround,
            boolean sprinting,
            boolean shiftKeyDown,
            boolean invulnerable,
            boolean flying,
            boolean mayfly,
            boolean instabuild,
            boolean mayBuild,
            float flyingSpeed,
            float walkingSpeed,
            float health,
            float absorption,
            int food,
            float saturation,
            int air,
            int experienceLevel,
            int totalExperience,
            float experienceProgress,
            int selectedSlot,
            List<ItemStack> inventory,
            List<MobEffectInstance> effects,
            UUID menuSessionId,
            String menuType,
            int menuStateId,
            List<ItemStack> menuItems,
            ItemStack cursor
    ) {
        public DecodedPlayerState {
            inventory = inventory.stream().map(ItemStack::copy).toList();
            effects = effects.stream().map(MobEffectInstance::new).toList();
            menuItems = menuItems.stream().map(ItemStack::copy).toList();
            cursor = cursor.copy();
        }

        private void validate() throws ProtocolException {
            if (playerName.isBlank() || playerName.length() > 16
                    || food < 0 || food > 20 || saturation < 0
                    || health < 0 || absorption < 0 || air < 0
                    || experienceLevel < 0 || totalExperience < 0
                    || experienceProgress < 0 || experienceProgress > 1
                    || selectedSlot < 0
                    || selectedSlot >= Inventory.getSelectionSize()
                    || menuType.isBlank() || menuStateId < 0) {
                throw new ProtocolException(
                        "Player state contains an out-of-range value");
            }
        }

        @Override
        public List<ItemStack> inventory() {
            return inventory.stream().map(ItemStack::copy).toList();
        }

        @Override
        public List<ItemStack> menuItems() {
            return menuItems.stream().map(ItemStack::copy).toList();
        }

        @Override
        public List<MobEffectInstance> effects() {
            return effects.stream().map(MobEffectInstance::new).toList();
        }

        @Override
        public ItemStack cursor() {
            return cursor.copy();
        }
    }
}
