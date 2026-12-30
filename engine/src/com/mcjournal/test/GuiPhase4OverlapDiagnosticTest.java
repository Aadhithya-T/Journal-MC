package com.mcjournal.test;

import com.mcjournal.client.gui.*;

import java.util.List;

/**
 * Phase 4 verification test: rigorously tests WorldSelectScreen and WorldCreateScreen
 * across resolutions and GUI scale settings to guarantee zero out-of-bounds or overlap violations.
 */
public class GuiPhase4OverlapDiagnosticTest {

    public static void main(String[] args) {
        System.out.println("=== RUNNING GUI PHASE 4 OVERLAP DIAGNOSTIC TEST ===");
        runTests();
        System.out.println(">>> ALL GUI PHASE 4 OVERLAP TESTS PASSED SUCCESSFULLY! <<<");
    }

    public static void runTests() {
        int[][] resolutions = {
                {854, 480},
                {1280, 720},
                {1920, 1080},
                {2560, 1440}
        };

        int[] scales = {0, 1, 2}; // 0 = Auto

        GuiScaleManager scaleManager = new GuiScaleManager();

        for (int[] res : resolutions) {
            int resW = res[0];
            int resH = res[1];

            for (int scale : scales) {
                scaleManager.setRequestedScale(scale);
                scaleManager.update(resW, resH, resW, resH);
                int guiW = scaleManager.getGuiWidth();
                int guiH = scaleManager.getGuiHeight();

                // Test WorldSelectScreen
                WorldSelectScreen selectScreen = new WorldSelectScreen(null);
                selectScreen.init(guiW, guiH);
                List<GuiDiagnostics.Violation> selectViolations = GuiDiagnostics.checkScreen(selectScreen, null);
                if (!selectViolations.isEmpty()) {
                    for (GuiDiagnostics.Violation v : selectViolations) {
                        System.err.println("VIOLATION in SelectScreen (" + resW + "x" + resH + " scale=" + scale + "): " + v);
                    }
                    throw new AssertionError("WorldSelectScreen has " + selectViolations.size() + " layout violations at "
                            + resW + "x" + resH + " scale=" + scale);
                }

                // Test WorldCreateScreen
                WorldCreateScreen createScreen = new WorldCreateScreen(null);
                createScreen.init(guiW, guiH);
                List<GuiDiagnostics.Violation> createViolations = GuiDiagnostics.checkScreen(createScreen, null);
                if (!createViolations.isEmpty()) {
                    for (GuiDiagnostics.Violation v : createViolations) {
                        System.err.println("VIOLATION in CreateScreen (" + resW + "x" + resH + " scale=" + scale + "): " + v);
                    }
                    throw new AssertionError("WorldCreateScreen has " + createViolations.size() + " layout violations at "
                            + resW + "x" + resH + " scale=" + scale);
                }

                // Test WorldEditScreen
                com.mcjournal.client.WorldSaveManager.SavedWorld mockWorld =
                        new com.mcjournal.client.WorldSaveManager.SavedWorld();
                mockWorld.name = "Test World";
                mockWorld.biome = "Plains";
                mockWorld.seed = 12345L;
                mockWorld.worldWidth = 2500;
                mockWorld.worldDepth = 2500;
                mockWorld.worldHeight = 256;
                mockWorld.createdAt = "2026-11-02";
                WorldEditScreen editScreen = new WorldEditScreen(null, mockWorld);
                editScreen.init(guiW, guiH);
                checkNoViolations(editScreen, "WorldEditScreen", resW, resH, scale);

                // Test TitleScreen
                TitleScreen titleScreen = new TitleScreen(null);
                titleScreen.init(guiW, guiH);
                checkNoViolations(titleScreen, "TitleScreen", resW, resH, scale);

                // Test OptionsScreen
                OptionsScreen optionsScreen = new OptionsScreen(null, null);
                optionsScreen.init(guiW, guiH);
                checkNoViolations(optionsScreen, "OptionsScreen", resW, resH, scale);

                // Test EscapeMenuScreen
                EscapeMenuScreen escapeScreen = new EscapeMenuScreen(null);
                escapeScreen.init(guiW, guiH);
                checkNoViolations(escapeScreen, "EscapeMenuScreen", resW, resH, scale);

                // Test JournalStatsScreen
                JournalStatsScreen journalScreen = new JournalStatsScreen(null, null);
                journalScreen.init(guiW, guiH);
                checkNoViolations(journalScreen, "JournalStatsScreen", resW, resH, scale);

                // Test ConfirmScreen
                ConfirmScreen confirmScreen = new ConfirmScreen(null, "Confirm?", "Proceed with action?\nThis cannot be undone.", () -> {}, () -> {});
                confirmScreen.init(guiW, guiH);
                checkNoViolations(confirmScreen, "ConfirmScreen", resW, resH, scale);
            }
        }

        System.out.println("[Phase 4 Diagnostics] Verified all 8 screens across 12 resolution/scale configurations: 0 violations.");
    }

    private static void checkNoViolations(Screen screen, String name, int resW, int resH, int scale) {
        List<GuiDiagnostics.Violation> violations = GuiDiagnostics.checkScreen(screen, null);
        if (!violations.isEmpty()) {
            for (GuiDiagnostics.Violation v : violations) {
                System.err.println("VIOLATION in " + name + " (" + resW + "x" + resH + " scale=" + scale + "): " + v);
            }
            throw new AssertionError(name + " has " + violations.size() + " layout violations at "
                    + resW + "x" + resH + " scale=" + scale);
        }
    }
}

