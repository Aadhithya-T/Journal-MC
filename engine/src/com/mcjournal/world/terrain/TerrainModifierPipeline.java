package com.mcjournal.world.terrain;

import com.mcjournal.world.biome.Biome;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic pipeline of terrain modifiers applied in sequence during procedural generation.
 * Enables hybrid procedural/authored terrain (e.g. authored valleys, landmarks, POI clearing).
 */
public class TerrainModifierPipeline {

    private final List<TerrainModifier> modifiers = new ArrayList<>();
    private volatile boolean frozen = false;
    private volatile List<TerrainModifier> frozenSnapshot = null;

    public TerrainModifierPipeline() {}

    public TerrainModifierPipeline(List<TerrainModifier> initialModifiers) {
        if (initialModifiers != null) {
            for (TerrainModifier m : initialModifiers) {
                addModifier(m);
            }
        }
    }

    public synchronized void addModifier(TerrainModifier modifier) {
        if (frozen) {
            throw new IllegalStateException("Cannot add TerrainModifier to a frozen pipeline");
        }
        modifiers.add(Objects.requireNonNull(modifier, "TerrainModifier cannot be null"));
    }

    /**
     * Freezes this pipeline in registration order for lock-free deterministic V6 evaluation.
     * Snapshots each registered modifier and rejects any snapshot that does not declare
     * {@link TerrainModifier#isImmutable()} as {@code true}.
     *
     * <p>Idempotent once frozen. Note: {@code isImmutable()} is a cooperative contract;
     * callers and tests remain responsible for ensuring no shared mutable state leaks.</p>
     */
    public synchronized void freeze() {
        if (frozen) {
            return;
        }
        List<TerrainModifier> snapshotted = new ArrayList<>(modifiers.size());
        for (TerrainModifier modifier : modifiers) {
            TerrainModifier snap = modifier.snapshot();
            if (snap == null) {
                throw new IllegalStateException(
                    "TerrainModifier.snapshot() returned null for '" + modifier.getName() + "'"
                );
            }
            if (!snap.isImmutable()) {
                throw new IllegalStateException(
                    "TerrainModifier '" + modifier.getName()
                        + "' is not immutable after snapshot(); cannot freeze V6 pipeline"
                );
            }
            snapshotted.add(snap);
        }
        this.frozenSnapshot = List.copyOf(snapshotted);
        this.frozen = true;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public synchronized List<TerrainModifier> getModifiers() {
        List<TerrainModifier> snap = frozenSnapshot;
        if (snap != null) {
            return snap;
        }
        return Collections.unmodifiableList(new ArrayList<>(modifiers));
    }

    public synchronized int size() {
        List<TerrainModifier> snap = frozenSnapshot;
        return (snap != null) ? snap.size() : modifiers.size();
    }

    /**
     * Executes all registered height modifiers in sequential order.
     * Runs lock-free against the immutable snapshot once frozen.
     */
    public double applyHeightModifiers(int wx, int wz, double proceduralHeight) {
        List<TerrainModifier> snap = frozenSnapshot;
        if (snap != null) {
            double height = proceduralHeight;
            for (int i = 0; i < snap.size(); i++) {
                height = snap.get(i).modifyHeight(wx, wz, height);
            }
            return height;
        }
        synchronized (this) {
            double height = proceduralHeight;
            for (TerrainModifier modifier : modifiers) {
                height = modifier.modifyHeight(wx, wz, height);
            }
            return height;
        }
    }

    /**
     * Executes all registered biome modifiers in sequential order.
     * Runs lock-free against the immutable snapshot once frozen.
     */
    public Biome applyBiomeModifiers(int wx, int wz, Biome proceduralBiome) {
        List<TerrainModifier> snap = frozenSnapshot;
        if (snap != null) {
            Biome biome = proceduralBiome;
            for (int i = 0; i < snap.size(); i++) {
                biome = snap.get(i).modifyBiome(wx, wz, biome);
            }
            return biome;
        }
        synchronized (this) {
            Biome biome = proceduralBiome;
            for (TerrainModifier modifier : modifiers) {
                biome = modifier.modifyBiome(wx, wz, biome);
            }
            return biome;
        }
    }

    public static TerrainModifierPipeline empty() {
        return new TerrainModifierPipeline();
    }
}

