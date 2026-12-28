package com.mcjournal.block;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class Blocks {
    private static final List<BlockType> ALL_BLOCKS = new ArrayList<>();

    private static BlockType register(BlockType block) {
        ALL_BLOCKS.add(block);
        return block;
    }

    public static final BlockType AIR = register(new BlockType.Builder("air", (byte) 0)
            .name("Air").color("#000000").solid(false).transparent(true).hardness(-1.0f).build());

    public static final BlockType GRASS = register(new BlockType.Builder("grass_block", (byte) 1)
            .name("Grass Block").color("#5fa832").hardness(0.6f).properties(BlockProperties.SNOWY).build());

    public static final BlockType DIRT = register(new BlockType.Builder("dirt", (byte) 2)
            .name("Dirt").color("#866043").hardness(0.5f).build());

    public static final BlockType STONE = register(new BlockType.Builder("stone", (byte) 3)
            .name("Stone").color("#787878").hardness(1.5f).build());

    public static final BlockType COBBLESTONE = register(new BlockType.Builder("cobblestone", (byte) 4)
            .name("Cobblestone").color("#555555").hardness(2.0f).build());

    public static final BlockType SAND = register(new BlockType.Builder("sand", (byte) 5)
            .name("Sand").color("#dbd3a0").hardness(0.5f).build());

    public static final BlockType BEDROCK = register(new BlockType.Builder("bedrock", (byte) 6)
            .name("Bedrock").color("#222222").hardness(-1.0f).build());

    public static final BlockType OAK_LOG = register(new BlockType.Builder("oak_log", (byte) 7)
            .name("Oak Log").color("#674a27").hardness(2.0f).properties(BlockProperties.AXIS).build());

    public static final BlockType OAK_LEAVES = register(new BlockType.Builder("oak_leaves", (byte) 8)
            .name("Oak Leaves").color("#4ca028").hardness(0.2f).transparent(true).build());

    public static final BlockType WATER = register(new BlockType.Builder("water", (byte) 10)
            .name("Water").color("#2762d6").fluid(true).properties(BlockProperties.LEVEL).build());

    public static final BlockType BIRCH_LOG = register(new BlockType.Builder("birch_log", (byte) 11)
            .name("Birch Log").color("#eaeaea").hardness(2.0f).properties(BlockProperties.AXIS).build());

    public static final BlockType BIRCH_LEAVES = register(new BlockType.Builder("birch_leaves", (byte) 12)
            .name("Birch Leaves").color("#5db532").hardness(0.2f).transparent(true).build());

    public static final BlockType TALL_GRASS = register(new BlockType.Builder("tall_grass", (byte) 13)
            .name("Tall Grass").color("#5fa832").plant(true).build());

    public static final BlockType POPPY = register(new BlockType.Builder("poppy", (byte) 14)
            .name("Poppy").color("#dd2222").plant(true).build());

    public static final BlockType DANDELION = register(new BlockType.Builder("dandelion", (byte) 15)
            .name("Dandelion").color("#ffdd00").plant(true).build());

    public static final BlockType GRAVEL = register(new BlockType.Builder("gravel", (byte) 16)
            .name("Gravel").color("#7e7c7a").hardness(0.6f).build());

    public static final BlockType ANDESITE = register(new BlockType.Builder("andesite", (byte) 17)
            .name("Andesite").color("#828383").hardness(1.5f).build());

    public static final BlockType DIORITE = register(new BlockType.Builder("diorite", (byte) 18)
            .name("Diorite").color("#b3b3b6").hardness(1.5f).build());

    public static final BlockType SPRUCE_LOG = register(new BlockType.Builder("spruce_log", (byte) 19)
            .name("Spruce Log").color("#3b2715").hardness(2.0f).properties(BlockProperties.AXIS).build());

    public static final BlockType SPRUCE_LEAVES = register(new BlockType.Builder("spruce_leaves", (byte) 20)
            .name("Spruce Leaves").color("#2e583b").hardness(0.2f).transparent(true).build());

    public static final BlockType DARK_OAK_LOG = register(new BlockType.Builder("dark_oak_log", (byte) 21)
            .name("Dark Oak Log").color("#2c1e13").hardness(2.0f).properties(BlockProperties.AXIS).build());

    public static final BlockType DARK_OAK_LEAVES = register(new BlockType.Builder("dark_oak_leaves", (byte) 22)
            .name("Dark Oak Leaves").color("#234b1a").hardness(0.2f).transparent(true).build());

    public static final BlockType FERN = register(new BlockType.Builder("fern", (byte) 23)
            .name("Fern").color("#3f7c2c").plant(true).build());

    public static final BlockType CORNFLOWER = register(new BlockType.Builder("cornflower", (byte) 24)
            .name("Cornflower").color("#4669d4").plant(true).build());

    public static final BlockType OXEYE_DAISY = register(new BlockType.Builder("oxeye_daisy", (byte) 25)
            .name("Oxeye Daisy").color("#f2f2e8").plant(true).build());

    public static final BlockType DEAD_BUSH = register(new BlockType.Builder("dead_bush", (byte) 26)
            .name("Dead Bush").color("#8a6239").plant(true).build());

    // E3 Ecological surface blocks (IDs >= 27; appended last so existing stateIds remain frozen)
    public static final BlockType SNOW = register(new BlockType.Builder("snow", (byte) 27)
            .name("Snow").color("#eef3f8").hardness(0.2f).build());

    public static final BlockType PACKED_ICE = register(new BlockType.Builder("packed_ice", (byte) 28)
            .name("Packed Ice").color("#90bee4").hardness(0.5f).build());

    public static final BlockType MOSS_BLOCK = register(new BlockType.Builder("moss_block", (byte) 29)
            .name("Moss Block").color("#5c8048").hardness(0.3f).build());

    public static final BlockType COARSE_DIRT = register(new BlockType.Builder("coarse_dirt", (byte) 30)
            .name("Coarse Dirt").color("#7a5c44").hardness(0.5f).build());

    static {
        // Eagerly trigger BlockStateRegistry so default states are bound on class load
        BlockStateRegistry.getTotalStates();
    }

    private Blocks() {}

    public static BlockState state(BlockType block) {
        return block != null ? block.getDefaultState() : AIR.getDefaultState();
    }

    public static List<BlockType> getAll() {
        return Collections.unmodifiableList(ALL_BLOCKS);
    }
}
