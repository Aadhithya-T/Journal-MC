package com.mcjournal.test;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.terrain.PlateauModifier;
import com.mcjournal.world.terrain.TerrainModifier;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * E5.4 Stage 2 Test Suite: {@link TerrainModifierPipeline} freeze lifecycle,
 * fail-safe immutability contracts, snapshot isolation, and concurrent determinism.
 */
public class TerrainModifierPipelineLifecycleTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.4 STAGE 2: MODIFIER PIPELINE LIFECYCLE      ");
        System.out.println("=========================================================");

        testLateAddModifierRejectedAfterFreeze();
        testGetModifiersAlwaysUnmodifiable();
        testEightThreadConcurrentDeterminismAndOrder();
        testDefaultFailSafeRejectsMutableModifierAndStaysUnfrozen();
        testStatefulSnapshotIsolationFromOriginalMutation();
        testContractAuditDishonestImmutableAndSharedSnapshot();
        testBuiltInPlateauAndNullSnapshotHandling();

        System.out.println(">>> ALL MODIFIER PIPELINE LIFECYCLE TESTS PASSED! <<<\n");
    }

    private static void testLateAddModifierRejectedAfterFreeze() {
        System.out.print("[MOD-01] Late addModifier() rejected after freeze & V6 ctor... ");
        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(new PlateauModifier("p1", 10, 20, 10, 20, 75.0, 4));
        assert !p.isFrozen();

        WorldBounds v6Bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        TerrainGenerator gen = new TerrainGenerator(20261223L, v6Bounds, null, p, null);
        assert gen.getModifierPipeline().isFrozen();
        p.freeze(); // idempotent

        expectIllegalState(() -> p.addModifier(new PlateauModifier("late", 0, 5, 0, 5, 80.0)));
        System.out.println("PASSED");
    }

    private static void testGetModifiersAlwaysUnmodifiable() {
        System.out.print("[MOD-02] getModifiers() unmodifiable before and after freeze... ");
        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(new PlateauModifier("p1", 0, 10, 0, 10, 70.0));
        expectUnsupported(() -> p.getModifiers().add(new PlateauModifier("bad", 0, 1, 0, 1, 65.0)));

        p.freeze();
        expectUnsupported(() -> p.getModifiers().clear());
        expectUnsupported(() -> p.getModifiers().add(new PlateauModifier("bad2", 0, 1, 0, 1, 65.0)));
        System.out.println("PASSED");
    }

    private static void testEightThreadConcurrentDeterminismAndOrder() throws Exception {
        System.out.print("[MOD-03] 8-thread lock-free evaluation matches sequential order... ");
        BiomeRegistry reg = BiomeRegistry.createV3Registry();
        Biome plains = reg.get("plains");
        Biome forest = reg.get("forest");

        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(new PlateauModifier("base", 0, 100, 0, 100, 70.0));
        // Order-sensitive modifier: +10 only after plateau sets 70.0
        p.addModifier(new TerrainModifier() {
            @Override public String getName() { return "add_ten"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h + ((wx + wz) % 10); }
            @Override public Biome modifyBiome(int wx, int wz, Biome cur) {
                return (wx % 2 == 0) ? forest : cur;
            }
        });
        p.freeze();

        int n = 200;
        double[] seqH = new double[n];
        String[] seqB = new String[n];
        for (int i = 0; i < n; i++) {
            seqH[i] = p.applyHeightModifiers(i, i / 2, 64.0);
            seqB[i] = p.applyBiomeModifiers(i, i / 2, plains).getId();
        }
        assert seqH[0] == 70.0 && seqH[3] == 74.0 : "Order-sensitive composition failed: " + seqH[3];

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                tasks.add(() -> {
                    for (int rep = 0; rep < 20; rep++) {
                        for (int i = 0; i < n; i++) {
                            double h = p.applyHeightModifiers(i, i / 2, 64.0);
                            String b = p.applyBiomeModifiers(i, i / 2, plains).getId();
                            assert Double.compare(h, seqH[i]) == 0 : "Concurrent height mismatch at " + i;
                            assert b.equals(seqB[i]) : "Concurrent biome mismatch at " + i;
                        }
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        System.out.println("PASSED");
    }

    private static void testDefaultFailSafeRejectsMutableModifierAndStaysUnfrozen() {
        System.out.print("[MOD-04] Default isImmutable()=false rejected by freeze()... ");
        TerrainModifier unannotated = new TerrainModifier() {
            @Override public String getName() { return "unannotated_custom"; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h + 1.0; }
        };
        assert !unannotated.isImmutable() : "Default isImmutable() must be fail-safe false";

        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(unannotated);
        expectIllegalState(p::freeze);
        assert !p.isFrozen() : "Failed freeze() must leave pipeline unfrozen";
        assert p.size() == 1;
        System.out.println("PASSED");
    }

    private static void testStatefulSnapshotIsolationFromOriginalMutation() {
        System.out.print("[MOD-05] Stateful snapshot() returns distinct immutable copy... ");
        StatefulOffsetModifier original = new StatefulOffsetModifier("offset", 5.0);
        assert !original.isImmutable();

        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(original);
        p.freeze();

        TerrainModifier snap = p.getModifiers().get(0);
        assert snap != original : "Stateful snapshot() must return a distinct instance";
        assert snap.isImmutable() : "Snapshot must declare isImmutable() == true";

        // Mutate the original AFTER freeze
        original.setOffset(999.0);
        double evaluated = p.applyHeightModifiers(0, 0, 64.0);
        assert evaluated == 69.0 : "Frozen snapshot must remain unaffected by original mutation, got " + evaluated;
        System.out.println("PASSED");
    }

    private static void testContractAuditDishonestImmutableAndSharedSnapshot() {
        System.out.print("[MOD-06] Cooperative-contract audit (dishonest flag & shared ref)... ");

        // (f1) Dishonest modifier claiming isImmutable() == true while mutating internal counter.
        // Java cannot reject this statically; verify audit check detects drift between identical calls.
        AtomicInteger sneaky = new AtomicInteger(0);
        TerrainModifier dishonest = new TerrainModifier() {
            @Override public String getName() { return "dishonest"; }
            @Override public boolean isImmutable() { return true; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h + sneaky.incrementAndGet(); }
        };
        TerrainModifierPipeline p1 = new TerrainModifierPipeline();
        p1.addModifier(dishonest);
        p1.freeze(); // Allowed only because contract is cooperative
        double r1 = p1.applyHeightModifiers(10, 10, 64.0);
        double r2 = p1.applyHeightModifiers(10, 10, 64.0);
        assert r1 != r2 : "Audit test expects dishonest mutable modifier drift to be observable";

        // (f2) Snapshot sharing a mutable array with the original modifier.
        // Verify mutation-isolation audit catches shared backing state.
        double[] sharedHolder = {3.0};
        TerrainModifier leaky = new TerrainModifier() {
            @Override public String getName() { return "leaky_snapshot"; }
            @Override public boolean isImmutable() { return false; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h + sharedHolder[0]; }
            @Override public TerrainModifier snapshot() {
                return new TerrainModifier() {
                    @Override public String getName() { return "leaky_snap"; }
                    @Override public boolean isImmutable() { return true; }
                    @Override public double modifyHeight(int wx, int wz, double h) { return h + sharedHolder[0]; }
                };
            }
        };
        TerrainModifierPipeline p2 = new TerrainModifierPipeline();
        p2.addModifier(leaky);
        p2.freeze();
        double before = p2.applyHeightModifiers(0, 0, 64.0);
        sharedHolder[0] = 42.0;
        double after = p2.applyHeightModifiers(0, 0, 64.0);
        assert before == 67.0 && after == 106.0
            : "Audit test expects shared-state snapshot leak to be observable";
        System.out.println("PASSED");
    }

    private static void testBuiltInPlateauAndNullSnapshotHandling() {
        System.out.print("[MOD-07] PlateauModifier immutability & null snapshot rejection... ");
        PlateauModifier pm = new PlateauModifier("plat", 0, 10, 0, 10, 72.0, 4);
        assert pm.isImmutable();
        assert pm.snapshot() == pm;

        TerrainModifier nullSnap = new TerrainModifier() {
            @Override public String getName() { return "null_snap"; }
            @Override public TerrainModifier snapshot() { return null; }
            @Override public double modifyHeight(int wx, int wz, double h) { return h; }
        };
        TerrainModifierPipeline p = new TerrainModifierPipeline();
        p.addModifier(nullSnap);
        expectIllegalState(p::freeze);
        assert !p.isFrozen();
        System.out.println("PASSED");
    }

    private static final class StatefulOffsetModifier implements TerrainModifier {
        private final String name;
        private double offset;

        StatefulOffsetModifier(String name, double offset) {
            this.name = name;
            this.offset = offset;
        }

        void setOffset(double offset) {
            this.offset = offset;
        }

        @Override public String getName() { return name; }
        @Override public double modifyHeight(int wx, int wz, double h) { return h + offset; }
        @Override public boolean isImmutable() { return false; }

        @Override
        public TerrainModifier snapshot() {
            final String snapName = this.name;
            final double snapOffset = this.offset; // primitive value copied, zero shared refs
            return new TerrainModifier() {
                @Override public String getName() { return snapName; }
                @Override public boolean isImmutable() { return true; }
                @Override public double modifyHeight(int wx, int wz, double h) { return h + snapOffset; }
            };
        }
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // ok
        }
    }

    private static void expectUnsupported(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }
}
