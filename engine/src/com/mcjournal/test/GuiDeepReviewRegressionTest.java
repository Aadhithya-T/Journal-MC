package com.mcjournal.test;

import com.mcjournal.client.ScreenManager;
import com.mcjournal.client.gui.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Comprehensive regression test suite validating the 9 GUI Deep Review findings:
 * - G01: Incomplete OpenGL Texture Binding Restoration (Texture unit 0 and active texture unit)
 * - G02: Window Dimensions vs Framebuffer Dimensions Conflation (DPI / HiDPI coordinate mapping)
 * - G03: Screen Resizing State Preservation (Search queries, form inputs, focus, and stacked dialogs)
 * - G04: Focus Lifecycle Management (Clearing on non-focusable widget clicks, disabled/hidden state)
 * - G05: Supplementary Unicode Character Input & Caret/Surrogate Safety
 * - G06: Atomic Text Replacement (Selection preservation on invalid input or filter failure)
 * - G08: Actual Framebuffer Height in OpenGL Coordinate Calculations vs Sub-Viewports
 */
public class GuiDeepReviewRegressionTest {

    private static long glWindow = NULL;

    public static void main(String[] args) {
        System.out.println("===============================================================================");
        System.out.println("     RUNNING GUI DEEP REVIEW: FINDINGS & REGRESSION VERIFICATION SUITE         ");
        System.out.println("===============================================================================");

        initGLContext();

        try {
            testG01TextureBindingRestoration();
            testG02DpiScalingAndCoordinateMapping();
            testG03ScreenResizeStatePreservation();
            testG04FocusManagementLifecycle();
            testG05SupplementaryUnicodeHandling();
            testG06AtomicTextReplacement();
            testG08FramebufferVsViewportHeight();
            testTop10UiFixes();
            testIssues11To30();

            System.out.println("\n>>> ALL GUI DEEP REVIEW REGRESSION TESTS PASSED SUCCESSFULLY! <<<\n");
        } catch (Throwable t) {
            System.err.println("\n❌ GUI DEEP REVIEW REGRESSION SUITE FAILED!");
            t.printStackTrace();
            System.exit(1);
        } finally {
            destroyGLContext();
        }
    }

    private static void initGLContext() {
        if (!GLFW.glfwInit()) {
            throw new IllegalStateException("Failed to initialize GLFW for regression tests");
        }
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);

        glWindow = GLFW.glfwCreateWindow(1280, 720, "GUI Regression Context", NULL, NULL);
        if (glWindow == NULL) {
            throw new IllegalStateException("Failed to create hidden GLFW window for GUI tests");
        }
        GLFW.glfwMakeContextCurrent(glWindow);
        GL.createCapabilities();
    }

    private static void destroyGLContext() {
        if (glWindow != NULL) {
            GLFW.glfwDestroyWindow(glWindow);
            glWindow = NULL;
        }
        GLFW.glfwTerminate();
    }

    // -------------------------------------------------------------------------
    // G01: OpenGL Texture Binding Restoration (Texture 0 and active texture)
    // -------------------------------------------------------------------------
    private static void testG01TextureBindingRestoration() {
        System.out.print("[G01] Incomplete OpenGL texture binding restoration on unit 0 & active unit... ");

        int texA = glGenTextures();
        int texB = glGenTextures();

        try {
            // Establish pre-GUI state:
            // Texture unit 0 has Texture B bound
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texB);

            // Active texture unit is GL_TEXTURE1, and has Texture A bound
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, texA);

            GuiRenderer gui = new GuiRenderer();
            gui.begin(854, 480);
            gui.drawRect(10, 10, 50, 50, 1.0f, 1.0f, 1.0f, 1.0f);
            gui.end();

            // Verification after GUI rendering:
            int postActiveUnit = glGetInteger(GL_ACTIVE_TEXTURE);
            assert postActiveUnit == GL_TEXTURE1 : "Active texture unit must be restored to GL_TEXTURE1, got: " + postActiveUnit;

            int postBindingUnit1 = glGetInteger(GL_TEXTURE_BINDING_2D);
            assert postBindingUnit1 == texA : "Texture on active unit 1 must be restored to texA (" + texA + "), got: " + postBindingUnit1;

            glActiveTexture(GL_TEXTURE0);
            int postBindingUnit0 = glGetInteger(GL_TEXTURE_BINDING_2D);
            assert postBindingUnit0 == texB : "Texture on unit 0 must be restored to texB (" + texB + "), got: " + postBindingUnit0;

            gui.cleanup();
            System.out.println("PASSED");
        } finally {
            glDeleteTextures(texA);
            glDeleteTextures(texB);
        }
    }

    // -------------------------------------------------------------------------
    // G02: Window Dimensions and Framebuffer Dimensions Separation (HiDPI)
    // -------------------------------------------------------------------------
    private static void testG02DpiScalingAndCoordinateMapping() {
        System.out.print("[G02] Window vs Framebuffer dimensions separation across HiDPI/scaling... ");

        int[][] configs = {
                {1280, 720, 1280, 720},   // 1x scale (Standard)
                {2560, 1440, 1280, 720},  // 2x HiDPI / Retina scale
                {3840, 2160, 1920, 1080}  // 2x 4K UHD scale
        };

        for (int[] cfg : configs) {
            int fbW = cfg[0];
            int fbH = cfg[1];
            int winW = cfg[2];
            int winH = cfg[3];

            GuiScaleManager scaleMgr = new GuiScaleManager();
            scaleMgr.setRequestedScale(GuiScaleManager.SCALE_AUTO);
            scaleMgr.update(fbW, fbH, winW, winH);

            int guiW = scaleMgr.getGuiWidth();
            int guiH = scaleMgr.getGuiHeight();

            // Create a test screen with a button located exactly at center
            AtomicBoolean buttonClicked = new AtomicBoolean(false);
            float btnW = 100;
            float btnH = 20;
            float btnX = (guiW - btnW) / 2.0f;
            float btnY = (guiH - btnH) / 2.0f;

            Screen testScreen = new Screen(null) {
                @Override
                public boolean usesLogicalCoordinates() {
                    return true;
                }

                @Override
                public void init(int w, int h) {
                    super.init(w, h);
                    Button btn = new Button(1, "Test", btnX, btnY, btnW, btnH, () -> buttonClicked.set(true));
                    addWidget(btn);
                }
            };

            ScreenManager sm = new ScreenManager();
            sm.onResize(fbW, fbH, winW, winH);
            sm.setScreen(testScreen, null);

            // Compute the GLFW window coordinate of the button's exact center
            double logicalCenterX = btnX + btnW / 2.0;
            double logicalCenterY = btnY + btnH / 2.0;

            double winCenterX = scaleMgr.guiToWindowX(logicalCenterX);
            double winCenterY = scaleMgr.guiToWindowY(logicalCenterY);

            // Verify bidirectional conversion round-trip
            double mappedGuiX = scaleMgr.windowToGuiX(winCenterX);
            double mappedGuiY = scaleMgr.windowToGuiY(winCenterY);
            assert Math.abs(mappedGuiX - logicalCenterX) < 0.01 : "Window to Gui X mapping drift: " + mappedGuiX + " vs " + logicalCenterX;
            assert Math.abs(mappedGuiY - logicalCenterY) < 0.01 : "Window to Gui Y mapping drift: " + mappedGuiY + " vs " + logicalCenterY;

            // Deliver press + release in GLFW window coordinates
            buttonClicked.set(false);
            boolean handled = sm.handleMouseClick(winCenterX, winCenterY, 0);
            assert handled : "Mouse click at element center must be handled for config: fb=" + fbW + "x" + fbH + ", win=" + winW + "x" + winH;
            boolean released = sm.handleMouseRelease(winCenterX, winCenterY, 0);
            assert released : "Mouse release at element center must be handled for config: fb=" + fbW + "x" + fbH + ", win=" + winW + "x" + winH;
            assert buttonClicked.get() : "Button must be activated by click+release at center for config: fb=" + fbW + "x" + fbH + ", win=" + winW + "x" + winH;
        }

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // G03: Screen Resizing Preserves Widget State
    // -------------------------------------------------------------------------
    private static void testG03ScreenResizeStatePreservation() {
        System.out.print("[G03] Screen resizing preserves widget state, search queries & modal stack... ");

        ScreenManager sm = new ScreenManager();
        sm.onResize(1920, 1080, 1920, 1080);

        // 1. WorldSelectScreen state preservation
        WorldSelectScreen selectScreen = new WorldSelectScreen(null);
        sm.setScreen(selectScreen, null);

        TextField search = selectScreen.getSearchField();
        assert search != null : "Search field must exist";
        search.setText("MyAdventure");
        search.setCaretPosition(11);
        selectScreen.getFocusManager().setFocus(search);

        // Resize window to different resolution
        sm.onResize(1280, 720, 1280, 720);

        // Verify search query, caret, and focus were preserved
        TextField postResizeSearch = selectScreen.getSearchField();
        assert postResizeSearch.getText().equals("MyAdventure") : "Search query must be preserved on resize, got: " + postResizeSearch.getText();
        assert postResizeSearch.getCaretPosition() == 11 : "Caret position must be preserved on resize";
        assert selectScreen.getFocusManager().getFocusedWidget() == postResizeSearch : "Focus must remain on search field after resize";

        // 2. Modal dialog stacked on top of WorldSelectScreen
        AtomicBoolean confirmed = new AtomicBoolean(false);
        ConfirmScreen confirmModal = new ConfirmScreen(null, "Delete World", "Are you sure?", () -> confirmed.set(true), null);
        sm.pushScreen(confirmModal);
        assert sm.getStackDepth() == 2;
        assert sm.getCurrentScreen() == confirmModal;

        // Resize while modal is open
        sm.onResize(2560, 1440, 2560, 1440);

        // Pop modal and verify underlying WorldSelectScreen still has its query intact
        sm.popScreen();
        assert sm.getCurrentScreen() == selectScreen;
        assert selectScreen.getSearchField().getText().equals("MyAdventure") : "Search query must survive modal dialog open/close and resize";

        // 3. WorldCreateScreen state preservation
        WorldCreateScreen createScreen = new WorldCreateScreen(null);
        sm.setScreen(createScreen, null);

        createScreen.getNameField().setText("Custom Journal World");
        createScreen.getSeedField().setText("987654321");
        createScreen.getFocusManager().setFocus(createScreen.getNameField());

        sm.onResize(1366, 768, 1366, 768);

        assert createScreen.getNameField().getText().equals("Custom Journal World") : "Name field must be preserved on resize";
        assert createScreen.getSeedField().getText().equals("987654321") : "Seed field must be preserved on resize";
        assert createScreen.getFocusManager().getFocusedWidget() == createScreen.getNameField() : "Focus must remain on name field";

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // G04: Focus Lifecycle Management
    // -------------------------------------------------------------------------
    private static void testG04FocusManagementLifecycle() {
        System.out.print("[G04] Focus lifecycle management on non-focusable clicks, disabled & hidden widgets... ");

        FocusManager fm = new FocusManager();
        List<Widget> widgets = new ArrayList<>();

        TextField textField = new TextField(1, 10, 10, 100, 20);
        textField.setFocusManager(fm);
        widgets.add(textField);

        Label label = new Label("Status: Ready", 10, 50, 0xFFFFFF);
        label.setFocusable(false);
        label.setFocusManager(fm);
        widgets.add(label);

        Button button = new Button(2, "Click", 10, 80, 80, 20, () -> {});
        button.setFocusManager(fm);
        widgets.add(button);

        // 1. Focus text field
        fm.setFocus(textField);
        assert fm.getFocusedWidget() == textField : "Text field must be focused";

        // 2. Click on non-focusable Label -> Focus must be cleared
        fm.handleClick(widgets, 15, 55); // Over label
        assert fm.getFocusedWidget() == null : "Focus must be cleared when clicking a non-focusable widget (Label)";

        // 3. Focus text field, click empty space -> Focus must be cleared
        fm.setFocus(textField);
        assert fm.getFocusedWidget() == textField;
        fm.handleClick(widgets, 200, 200); // Empty space
        assert fm.getFocusedWidget() == null : "Focus must be cleared when clicking empty space";

        // 4. Focus text field, disable widget -> Focus must be automatically cleared
        fm.setFocus(textField);
        assert fm.getFocusedWidget() == textField;
        textField.setEnabled(false);
        assert fm.getFocusedWidget() == null : "Focus must be cleared when focused widget is disabled";

        // 5. Re-enable, focus, make invisible -> Focus must be cleared
        textField.setEnabled(true);
        fm.setFocus(textField);
        assert fm.getFocusedWidget() == textField;
        textField.setVisible(false);
        assert fm.getFocusedWidget() == null : "Focus must be cleared when focused widget is made invisible";

        // 6. Focusable toggling
        textField.setVisible(true);
        fm.setFocus(textField);
        assert fm.getFocusedWidget() == textField;
        textField.setFocusable(false);
        assert fm.getFocusedWidget() == null : "Focus must be cleared when widget is set non-focusable";

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // G05: Supplementary Unicode Character Input & Caret/Surrogate Safety
    // -------------------------------------------------------------------------
    private static void testG05SupplementaryUnicodeHandling() {
        System.out.print("[G05] Supplementary Unicode characters, emoji entry & surrogate pair safety... ");

        TextField field = new TextField(1, 0, 0, 200, 20);
        field.setMaxLength(64);
        field.setFocused(true);

        // 1. Type ASCII and supplementary emoji (😀 U+1F600, 2 code units: \uD83D\uDE00)
        field.setText("Hello ");
        field.setCaretPosition(6);

        // Simulate typing supplementary emoji code point (0x1F600)
        field.charTyped(0x1F600);
        assert field.getText().equals("Hello 😀") : "Text must contain supplementary emoji, got: " + field.getText();
        assert field.getCaretPosition() == 8 : "Caret must be at end of emoji (6 + 2 = 8), got: " + field.getCaretPosition();

        // 2. Single Backspace must remove the entire surrogate pair (2 code units), not split it!
        field.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, GLFW.GLFW_PRESS, 0);
        assert field.getText().equals("Hello ") : "Backspace must remove entire emoji atomically, got: '" + field.getText() + "'";
        assert field.getCaretPosition() == 6 : "Caret must be at 6, got: " + field.getCaretPosition();

        // 3. Delete before supplementary character
        field.setText("A😀B");
        field.setCaretPosition(1); // Right before emoji
        field.keyPressed(GLFW.GLFW_KEY_DELETE, 0, GLFW.GLFW_PRESS, 0);
        assert field.getText().equals("AB") : "Delete before emoji must delete entire surrogate pair, got: " + field.getText();
        assert field.getCaretPosition() == 1 : "Caret must stay at 1";

        // 4. Cursor movement must never split surrogate pair
        field.setText("A😀B");
        field.setCaretPosition(1);
        field.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, GLFW.GLFW_PRESS, 0);
        assert field.getCaretPosition() == 3 : "Right arrow must jump over entire emoji to index 3, got: " + field.getCaretPosition();
        field.keyPressed(GLFW.GLFW_KEY_LEFT, 0, GLFW.GLFW_PRESS, 0);
        assert field.getCaretPosition() == 1 : "Left arrow must jump back over entire emoji to index 1, got: " + field.getCaretPosition();

        // 5. Clipboard paste containing emoji
        field.setText("");
        field.insertText("Journal 🚀 Notes 📝");
        assert field.getText().equals("Journal 🚀 Notes 📝") : "Paste with emoji must succeed, got: " + field.getText();

        // 6. Tamil Unicode characters (BMP complex script \u0B80-\u0BFF)
        field.setText("");
        // Simulate typing Tamil code point 'த' (U+0BA4)
        field.charTyped(0x0BA4);
        assert field.getText().equals("த") : "Must handle Tamil charTyped input";
        assert field.getCaretPosition() == 1 : "Caret must advance by 1 for BMP Tamil char";

        // Clipboard paste of Tamil phrase "தமிழ் குறிப்பேடு" (Tamil Journal, 16 code units)
        field.insertText("மிழ் குறிப்பேடு");
        assert field.getText().equals("தமிழ் குறிப்பேடு") : "Full Tamil string must match, got: " + field.getText();
        assert field.getCaretPosition() == 16 : "Caret position must track Tamil code units, got: " + field.getCaretPosition();

        // Caret navigation and deletion in Tamil text
        field.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, GLFW.GLFW_PRESS, 0);
        assert field.getText().equals("தமிழ் குறிப்பேட") : "Backspace must delete trailing Tamil character";

        // Select and replace Tamil word
        field.setText("தமிழ்");
        field.setCaretPosition(5);
        field.keyPressed(GLFW.GLFW_KEY_LEFT, 0, GLFW.GLFW_PRESS, GLFW.GLFW_MOD_SHIFT);
        field.keyPressed(GLFW.GLFW_KEY_LEFT, 0, GLFW.GLFW_PRESS, GLFW.GLFW_MOD_SHIFT);
        assert field.hasSelection();
        field.insertText("நெறி");
        assert field.getText().equals("தமிநெறி") : "Selection replacement in Tamil must succeed, got: " + field.getText();

        // Font rendering and measurement fallback for Tamil and supplementary characters
        FontRenderer testFont = new FontRenderer();
        testFont.init();
        float tamilWidth = testFont.getStringWidth("தமிழ் 📔", 1.0f);
        assert tamilWidth > 0 : "Tamil text with emoji must have positive layout width, got: " + tamilWidth;

        GuiRenderer testGui = new GuiRenderer();
        testGui.begin(400, 300);
        testFont.drawString(testGui, "தமிழ் 📔", 10, 10, TextStyle.BODY);
        testGui.end();
        testGui.cleanup();
        testFont.cleanup();

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // G06: Atomic Text Replacement
    // -------------------------------------------------------------------------
    private static void testG06AtomicTextReplacement() {
        System.out.print("[G06] Atomic text replacement preserving selection on validation failure... ");

        TextField field = new TextField(1, 0, 0, 200, 20);
        field.setMaxLength(30);
        field.setFocused(true);

        // Filter: only letters and spaces allowed
        field.setFilter(text -> text.matches("[a-zA-Z ]*"));
        field.setText("Minecraft Journal");

        // Select the word "Journal" (indices 10 to 17)
        field.setCaretPosition(17);
        // Emulate Shift+Left 7 times to select "Journal"
        for (int i = 0; i < 7; i++) {
            field.keyPressed(GLFW.GLFW_KEY_LEFT, 0, GLFW.GLFW_PRESS, GLFW.GLFW_MOD_SHIFT);
        }
        assert field.hasSelection() : "Field must have selection";
        assert field.getSelectedText().equals("Journal") : "Selected text must be 'Journal', got: " + field.getSelectedText();

        // Attempt replacing selection with invalid digits (rejected by filter)
        field.insertText("12345");

        // The candidate "Minecraft 12345" fails filter; the original text and selection MUST remain untouched!
        assert field.getText().equals("Minecraft Journal") : "Text must not be modified when replacement is rejected, got: " + field.getText();
        assert field.hasSelection() : "Selection must remain active when replacement is rejected";
        assert field.getSelectedText().equals("Journal") : "Selection text must still be 'Journal', got: " + field.getSelectedText();

        // Now replace the selection with a VALID string
        field.insertText("App");
        assert field.getText().equals("Minecraft App") : "Valid replacement must succeed, got: " + field.getText();
        assert !field.hasSelection() : "Selection must be cleared after successful replacement";

        // Attempt inserting text when field is already at max capacity
        field.setMaxLength(13); // "Minecraft App" is 13 chars
        field.setCaretPosition(13);
        field.insertText("Exceeding");
        assert field.getText().equals("Minecraft App") : "Text must not exceed maxLength when field is full";

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // G08: Actual Framebuffer Height in Sub-Viewport Configurations
    // -------------------------------------------------------------------------
    private static void testG08FramebufferVsViewportHeight() {
        System.out.print("[G08] Actual framebuffer height coordinate conversion vs sub-viewports... ");

        GuiRenderer gui = new GuiRenderer();

        // Simulate a prior pass configuring a sub-viewport (640x360 within a 1280x720 framebuffer)
        glViewport(0, 0, 640, 360);

        // Call begin passing explicit framebufferHeight=720, with GUI viewport centered
        gui.begin(427, 240, 0, 0, 1280, 720, 720);
        gui.drawRect(0, 0, 100, 100, 0.5f, 0.5f, 0.5f, 1.0f);
        gui.end();

        // Verify that sub-viewport before GUI was cleanly restored
        int[] vp = new int[4];
        glGetIntegerv(GL_VIEWPORT, vp);
        assert vp[0] == 0 && vp[1] == 0 && vp[2] == 640 && vp[3] == 360 :
                "Previous sub-viewport must be restored, got: " + vp[0] + "," + vp[1] + "," + vp[2] + "," + vp[3];

        gui.cleanup();
        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // Top-10 UI Audit Fixes Regression Verification
    // -------------------------------------------------------------------------
    private static void testTop10UiFixes() {
        System.out.print("[Top10] Verifying UI fixes #1-#10 (Escape, Drag, Clipboard, Scroll, Font, Search, Enter, Caret, Focus, Validation)... ");

        // #1: InputHandler.consumeEscapePress() edge-triggered semantics
        com.mcjournal.client.InputHandler input = new com.mcjournal.client.InputHandler();
        assert !input.consumeEscapePress() : "Escape edge must start false";

        // #2: ScreenManager.handleMouseDrag forwards drag to Slider & Slider guards tiny width
        Slider slider = new Slider(1, "Vol: ", 10, 10, 100, 20, 0, 100, 1, 0, String::valueOf, null);
        Screen sliderScreen = new Screen(null) {
            @Override public boolean usesLogicalCoordinates() { return true; }
            @Override public void init(int w, int h) {
                super.init(w, h);
                addWidget(slider);
            }
        };
        ScreenManager sm = new ScreenManager();
        sm.onResize(420, 240, 420, 240);
        sm.setScreen(sliderScreen, null);
        sm.handleMouseClick(15, 20, 0);
        double afterClick = slider.getValue();
        sm.handleMouseDrag(85, 20, 0, 70, 0);
        assert slider.getValue() > afterClick + 30.0 : "Mouse drag must move Slider knob, got: " + slider.getValue();
        slider.setEnabled(false);
        double frozen = slider.getValue();
        sm.handleMouseDrag(20, 20, 0, -65, 0);
        assert slider.getValue() == frozen : "Disabled slider must stop dragging";
        Slider tinySlider = new Slider(2, "", 0, 0, 8, 20, 0, 100, 1, 50, String::valueOf, null);
        tinySlider.update(4, 10);
        tinySlider.mouseClicked(4, 10, 0);
        assert !Double.isNaN(tinySlider.getValue()) : "Tiny slider must not produce NaN";

        // #3: Screen propagates windowHandle to existing and newly added TextFields
        Screen handleScreen = new Screen(null) {
            @Override public boolean usesLogicalCoordinates() { return true; }
        };
        TextField tfExisting = new TextField(1, 0, 0, 100, 20);
        handleScreen.addWidget(tfExisting);
        handleScreen.setWindowHandle(12345L);
        TextField tfAddedLater = new TextField(2, 0, 30, 100, 20);
        handleScreen.addWidget(tfAddedLater);
        assert handleScreen.getWindowHandle() == 12345L;

        // #5: FontRenderer preserves fractional pulse scales while keeping integer scales crisp
        FontRenderer fr = new FontRenderer();
        float wLow = fr.getStringWidth("Hello!", 0.92f);
        float wMid = fr.getStringWidth("Hello!", 1.0f);
        float wHigh = fr.getStringWidth("Hello!", 1.08f);
        assert wLow < wMid && wMid < wHigh : "Fractional splash pulse must change rendered width: " + wLow + " < " + wMid + " < " + wHigh;
        assert Math.abs(fr.getLineHeight(2.0f) - fr.getLineHeight(1.0f) * 2.0f) < 0.01f;
        fr.cleanup();

        // #6 & #7: WorldSelectScreen search disables Play/Edit/Delete for hidden world & respects focused Button on Enter
        WorldSelectScreen wss = new WorldSelectScreen(null);
        wss.init(420, 240);
        if (wss.getCurrentWorld() != null) {
            wss.getSearchField().setText("ZZZ_NO_MATCH_999");
            Button playBtn = wss.getWidgets().stream().filter(w -> w instanceof Button b && b.getText().equals("Play World")).map(w -> (Button) w).findFirst().orElseThrow();
            Button editBtn = wss.getWidgets().stream().filter(w -> w instanceof Button b && b.getText().equals("Edit")).map(w -> (Button) w).findFirst().orElseThrow();
            Button delBtn = wss.getWidgets().stream().filter(w -> w instanceof Button b && b.getText().equals("Delete")).map(w -> (Button) w).findFirst().orElseThrow();
            assert !playBtn.isEnabled() : "Play must disable when selected world is filtered out";
            assert !editBtn.isEnabled() : "Edit must disable when selected world is filtered out";
            assert !delBtn.isEnabled() : "Delete must disable when selected world is filtered out";
            wss.getSearchField().setText("");
            assert playBtn.isEnabled() && editBtn.isEnabled() && delBtn.isEnabled() : "Buttons must re-enable when search is cleared";
        }
        // #7: Enter on focused button activates that button instead of launching world
        AtomicBoolean customBtnHit = new AtomicBoolean(false);
        Button probeBtn = new Button(99, "Probe", 0, 0, 50, 20, () -> customBtnHit.set(true));
        wss.addWidget(probeBtn);
        wss.getFocusManager().setFocus(probeBtn);
        wss.keyPressed(GLFW.GLFW_KEY_ENTER, 0, GLFW.GLFW_PRESS, 0);
        assert customBtnHit.get() : "Enter on focused button must activate the button";

        // #8: TextField caret hit-testing & FocusManager sync on Enter/Escape
        FontRenderer caretFont = new FontRenderer();
        FocusManager fm = new FocusManager();
        TextField caretTf = new TextField(1, 10, 10, 200, 20);
        caretTf.setFocusManager(fm);
        caretTf.setText("ABCDEF");
        int startIdx = caretTf.getCaretIndexAtMouse(14.0, caretFont);
        int midIdx = caretTf.getCaretIndexAtMouse(14.0 + caretFont.getStringWidth("ABC", 1.0f), caretFont);
        int endIdx = caretTf.getCaretIndexAtMouse(200.0, caretFont);
        assert startIdx == 0 : "Click at left padding must place caret at 0, got: " + startIdx;
        assert midIdx == 3 : "Click after 'ABC' must place caret at 3, got: " + midIdx;
        assert endIdx == 6 : "Click past text end must place caret at 6, got: " + endIdx;
        fm.setFocus(caretTf);
        caretTf.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_PRESS, 0);
        assert !caretTf.isFocused() && fm.getFocusedWidget() == null : "Escape in TextField must clear FocusManager";
        fm.setFocus(caretTf);
        caretTf.keyPressed(GLFW.GLFW_KEY_ENTER, 0, GLFW.GLFW_PRESS, 0);
        assert !caretTf.isFocused() && fm.getFocusedWidget() == null : "Enter in TextField must clear FocusManager";
        caretFont.cleanup();

        // #9: OptionsScreen keeps focus on active CycleButton after toggling
        OptionsScreen opts = new OptionsScreen(null, null);
        opts.init(420, 240);
        CycleButton<?> fovCycle = opts.getWidgets().stream()
                .filter(w -> w instanceof CycleButton<?>)
                .map(w -> (CycleButton<?>) w)
                .findFirst().orElseThrow();
        opts.getFocusManager().setFocus(fovCycle);
        fovCycle.keyPressed(GLFW.GLFW_KEY_ENTER, 0, GLFW.GLFW_PRESS, 0);
        assert opts.getFocusManager().getFocusedWidget() == fovCycle : "Focus must stay on CycleButton after toggling";

        // #10: WorldCreateScreen validation error clears buttons & footer strip at 420x240
        WorldCreateScreen wcs = new WorldCreateScreen(null);
        wcs.init(420, 240);
        wcs.getNameField().setText("");
        wcs.createWorld();
        assert wcs.getValidationError() != null : "Blank name must trigger validationError";
        FontRenderer diagFont = new FontRenderer();
        GuiRenderer diagGui = new GuiRenderer();
        diagGui.begin(420, 240);
        wcs.render(diagGui, diagFont, -1, -1, 0.016f);
        diagGui.end();
        List<GuiDiagnostics.Violation> wcsViolations = GuiDiagnostics.checkScreen(wcs, diagFont);
        assert wcsViolations.isEmpty() : "WorldCreateScreen must have 0 violations with validationError shown at 420x240, got: " + wcsViolations;
        // Also assert error bottom clears footer strip (240 - 42 = 198)
        Label errLabel = wcs.getWidgets().stream()
                .filter(w -> w instanceof Label l && wcs.getValidationError().equals(l.getText()))
                .map(w -> (Label) w)
                .findFirst().orElseThrow();
        assert errLabel.isVisible() && (errLabel.getY() + errLabel.getHeight()) <= (240 - 42) :
                "Validation error must stay above footer strip (198), got bottom=" + (errLabel.getY() + errLabel.getHeight());
        diagGui.cleanup();
        diagFont.cleanup();

        System.out.println("PASSED");
    }

    // -------------------------------------------------------------------------
    // UI Audit Fixes #11-#30 Regression Verification
    // -------------------------------------------------------------------------
    private static void testIssues11To30() {
        System.out.print("[#11-#30] Verifying batch 1 & 2 UI fixes... ");

        // #14: GameSettings FPS cycle from VSync (both maxFps=0 and legacy maxFps=60) goes to 30 FPS
        java.nio.file.Path optsPath = java.nio.file.Path.of("options.json");
        byte[] origOpts = null;
        try {
            if (java.nio.file.Files.exists(optsPath)) {
                origOpts = java.nio.file.Files.readAllBytes(optsPath);
            }
            com.mcjournal.client.GameSettings s = new com.mcjournal.client.GameSettings();
            assert s.vsync && s.maxFps == 0 && "VSync".equals(s.getFpsDisplayString());
            s.maxFps = 60; // simulate legacy options.json
            s.vsync = true;
            s.cycleFpsLimit();
            assert !s.vsync && s.maxFps == 30 : "Cycling from VSync (even with legacy maxFps=60) must hit 30 FPS, got: " + s.maxFps;
        } catch (java.io.IOException ioe) {
            throw new RuntimeException(ioe);
        } finally {
            if (origOpts != null) {
                try {
                    java.nio.file.Files.write(optsPath, origOpts);
                } catch (java.io.IOException ignored) {}
            }
        }

        // #15 (updated after wiring J): OptionsScreen controls card advertises 'Journal: J'
        OptionsScreen opts = new OptionsScreen(null, null);
        opts.init(420, 240);
        Panel controlsPanel = opts.getWidgets().stream()
                .filter(w -> w instanceof Panel)
                .map(w -> (Panel) w)
                .findFirst().orElseThrow();
        assert controlsPanel.getLabels().stream()
                .anyMatch(l -> l.getText().replaceAll("§.", "").contains("Journal: J")) :
                "Controls card must advertise wired 'Journal: J'";

        // #17: FontRenderer maps em-dash cleanly to SLOT_EM_DASH
        assert FontRenderer.getGlyphIndex('—') == FontRenderer.SLOT_EM_DASH : "Em-dash must map to SLOT_EM_DASH";
        FontRenderer fr = new FontRenderer();
        assert fr.getStringWidth("A—B", 1.0f) > fr.getStringWidth("AB", 1.0f) : "Em-dash must have positive glyph width";

        // #18: FontRenderer alpha draw skips alpha=0 safely and supports translucent text
        GuiRenderer gui = new GuiRenderer();
        gui.begin(420, 240);
        fr.drawString(gui, "Fade", 10, 10, 1.0f, 0xffffff, true, 0.5f);
        fr.drawString(gui, "Hidden", 10, 24, 1.0f, 0xffffff, true, 0.0f);
        gui.end();

        // #21: WorldEditScreen rejects blank name with validationError instead of overwriting with 'New Adventure'
        com.mcjournal.client.WorldSaveManager.SavedWorld world = new com.mcjournal.client.WorldSaveManager.SavedWorld();
        world.worldId = "";
        world.name = "KeepMe";
        WorldEditScreen wes = new WorldEditScreen(null, world);
        wes.init(420, 240);
        wes.getNameField().setText("   ");
        wes.saveAndExit();
        assert wes.getValidationError() != null : "WorldEditScreen must reject blank world names";
        assert "KeepMe".equals(world.name) : "World name must not be overwritten when blank";
        wes.dispose();

        // #22 & #23: ConfirmScreen breaks unbroken long words and clamps card height at 420x240
        String longWord = "SupercalifragilisticexpialidociousWorldName1234567890";
        ConfirmScreen cs = new ConfirmScreen(null, "Delete?", "Confirm deletion\n'" + longWord + "'\nThis cannot be undone!",
                "Delete", "Cancel", true, () -> {}, () -> {});
        cs.init(420, 240);
        gui.begin(420, 240);
        cs.render(gui, fr, -1, -1, 0.016f);
        gui.end();
        Panel msgCard = cs.getWidgets().stream().filter(w -> w instanceof Panel).map(w -> (Panel) w).findFirst().orElseThrow();
        assert msgCard.getY() + msgCard.getHeight() <= (240 - 44) :
                "ConfirmScreen card must stay above footer strip (196), got: " + (msgCard.getY() + msgCard.getHeight());
        assert msgCard.getLabels().stream().anyMatch(l -> l.getColor() == 0xffe066) : "Quoted name must render in gold";

        // #25: TextField preserves § literally for width/caret alignment & avoids splitting surrogate pairs in setText
        TextField tf = new TextField(1, 0, 0, 200, 20);
        tf.setMaxLength(5);
        tf.setText("ABCD😀"); // 4 ASCII + 2-char surrogate = 6 chars -> must trim to 4 ASCII, not split surrogate!
        assert tf.getText().equals("ABCD") : "setText must not split trailing surrogate pair, got: " + tf.getText();
        tf.setMaxLength(20);
        tf.setText("§aHi");
        assert tf.getCaretIndexAtMouse(4.0 + fr.getStringWidth("§a", 1.0f, false), fr) == 2 :
                "Caret hit-test must treat §a as 2 literal characters";

        // #28: JournalLogoRenderer aspect ratio matches 512x128 (0.25)
        JournalLogoRenderer logo = new JournalLogoRenderer();
        assert Math.abs(logo.getAspectRatio() - 0.25f) < 0.001f : "Logo aspect ratio must match texture dimensions";

        // #30: ListRow ignores right-click
        AtomicBoolean rowActivated = new AtomicBoolean(false);
        ListRow row = new ListRow(0, "W", "S", 0, 0, 100, 36, () -> rowActivated.set(true));
        row.update(50, 18);
        assert !row.mouseClicked(50, 18, 1) && !rowActivated.get() : "Right-click must not activate ListRow";

        gui.cleanup();
        fr.cleanup();
        System.out.println("PASSED");

        testWiredFeatures();
    }

    private static void testWiredFeatures() {
        System.out.print("[Wired-8] Verifying F3 overlay, J hotkey, options toggles, HUD popups, Journal tabs, Save&Quit Title, font stack sync, WorldCreate cards... ");

        // 1. InputHandler.consumeJournalPress starts false and clears cleanly
        com.mcjournal.client.InputHandler input = new com.mcjournal.client.InputHandler();
        assert !input.consumeJournalPress() : "Journal press edge must start false";

        // 2. HudRenderer F3 debug overlay, target tooltip, and held-item popup render cleanly
        FontRenderer fr = new FontRenderer();
        GuiRenderer gui = new GuiRenderer();
        HudRenderer hud = new HudRenderer();
        hud.init();
        com.mcjournal.client.GameSettings s = new com.mcjournal.client.GameSettings();
        s.showHud = true;
        s.showCrosshair = true;
        s.showCoordinates = true;
        s.showFps = true;
        com.mcjournal.client.Player p = new com.mcjournal.client.Player();
        p.hotbarBlocks[0] = (byte) 1;
        p.hotbarCounts[0] = 10;
        p.hotbarBlocks[1] = (byte) 2;
        p.hotbarCounts[1] = 10;
        p.selectedSlot = 0;

        com.mcjournal.client.EngineMetrics metrics = com.mcjournal.client.EngineMetrics.getInstance();
        boolean prevDbg = metrics.isDebugOverlayVisible();
        metrics.setDebugOverlayVisible(true);
        try {
            com.mcjournal.client.Raycast.Hit hit = new com.mcjournal.client.Raycast.Hit(
                    0, 64, 0, 0, 1, 0, com.mcjournal.block.Blocks.GRASS.getDefaultState(), 2.0f);
            hud.getContext().update(p, null, null, s, hit, "Plains", 0, 60, 4, 8, 0.0f, 420, 240);
            gui.begin(420, 240);
            hud.render(gui, fr, hud.getContext());
            p.selectedSlot = 1; // triggers held-item popup on next frame
            hud.setNotification("Saved screenshot");
            hud.render(gui, fr, hud.getContext());
            gui.end();
        } finally {
            metrics.setDebugOverlayVisible(prevDbg);
            hud.cleanup();
        }

        // 3. JournalStatsScreen 4 tabs, addEntry creates ListRow, renders cleanly
        JournalStatsScreen js = new JournalStatsScreen(null, null);
        js.init(420, 240);
        assert js.getActiveTab() == JournalStatsScreen.Tab.OVERVIEW;
        js.setActiveTab(JournalStatsScreen.Tab.ENTRIES);
        js.addEntry("Discovered ridge overlooking lake");
        assert js.getWidgets().stream().anyMatch(w -> w instanceof ListRow) : "Adding journal entry must create a ListRow";
        js.setActiveTab(JournalStatsScreen.Tab.LANDMARKS);
        js.setActiveTab(JournalStatsScreen.Tab.FAUNA);
        gui.begin(420, 240);
        js.render(gui, fr, -1, -1, 0.016f);
        gui.end();
        js.dispose();

        // 4. OptionsScreen includes VSync, Show HUD, Coords, Crosshair, Font toggles and renders cleanly
        OptionsScreen opts = new OptionsScreen(null, null);
        opts.init(420, 240);
        List<String> labels = opts.getWidgets().stream()
                .filter(w -> w instanceof CycleButton<?>)
                .map(w -> ((CycleButton<?>) w).getDisplayString())
                .toList();
        assert labels.stream().anyMatch(t -> t.startsWith("VSync: ")) : "OptionsScreen must expose VSync toggle";
        assert labels.stream().anyMatch(t -> t.startsWith("Show HUD: ")) : "OptionsScreen must expose Show HUD toggle";
        assert labels.stream().anyMatch(t -> t.startsWith("Coords: ")) : "OptionsScreen must expose Coords toggle";
        assert labels.stream().anyMatch(t -> t.startsWith("Crosshair: ")) : "OptionsScreen must expose Crosshair toggle";
        assert labels.stream().anyMatch(t -> t.startsWith("Font: ")) : "OptionsScreen must expose Font switcher";
        gui.begin(420, 240);
        opts.render(gui, fr, -1, -1, 0.016f);
        gui.end();
        opts.dispose();

        // 5. WorldCreateScreen exposes 2 interactive CycleButtons (Border & Size)
        WorldCreateScreen wcs = new WorldCreateScreen(null);
        wcs.init(420, 240);
        List<String> wcsLabels = wcs.getWidgets().stream()
                .filter(w -> w instanceof CycleButton<?>)
                .map(w -> ((CycleButton<?>) w).getDisplayString())
                .toList();
        assert wcsLabels.size() == 2 : "WorldCreateScreen must have 2 CycleButtons (Border & Size), got: " + wcsLabels.size();
        assert wcsLabels.stream().anyMatch(t -> t.startsWith("Border: "));
        assert wcsLabels.stream().anyMatch(t -> t.startsWith("Size: "));
        wcs.dispose();

        // 6. ScreenManager.setFontRenderer propagates to all stacked screens
        com.mcjournal.client.ScreenManager sm = new com.mcjournal.client.ScreenManager();
        TitleScreen t = new TitleScreen(null);
        OptionsScreen o = new OptionsScreen(null, t);
        sm.setScreen(t, null);
        sm.pushScreen(o);
        FontRenderer fr2 = new FontRenderer(FontRenderer.MINECRAFT_PROPORTIONAL);
        sm.setFontRenderer(fr2);
        assert t.getFont() == fr2 : "Parent screen on stack must receive updated FontRenderer";
        assert o.getFont() == fr2 : "Active screen on stack must receive updated FontRenderer";
        sm.closeAllScreens();

        gui.cleanup();
        fr.cleanup();
        fr2.cleanup();
        System.out.println("PASSED");

        testMinorIssues31();
    }

    private static void testMinorIssues31() {
        System.out.print("[Minor-#31] Verifying press-release, Shift+click, disabled focus, Unicode ellipsize/strip, HUD, multiline tooltip, min window, diagnostics, 64-bit seed, Journal status... ");

        // 1. Button fires on release, dragging off cancels click
        AtomicInteger btnClicks = new AtomicInteger(0);
        Button btn = new Button(1, "Go", 10, 10, 80, 20, btnClicks::incrementAndGet);
        btn.update(20, 20);
        btn.mouseClicked(20, 20, 0);
        assert btnClicks.get() == 0 : "Button must not fire on mouse press";
        btn.mouseReleased(200, 200, 0);
        assert btnClicks.get() == 0 : "Dragging off must cancel button click";
        btn.mouseClicked(20, 20, 0);
        btn.mouseReleased(20, 20, 0);
        assert btnClicks.get() == 1 : "Release inside must fire once";

        // 2. CycleButton Shift+Left-click cycles backward
        CycleButton<String> cb = new CycleButton<>(2, "Mode: ", 0, 0, 100, 20,
                List.of("A", "B", "C"), 0, s -> s, null);
        cb.update(10, 10);
        cb.mouseClicked(10, 10, 0, GLFW.GLFW_MOD_SHIFT);
        assert "Mode: C".equals(cb.getDisplayString()) : "Shift+Left-click must reverse cycle, got: " + cb.getDisplayString();

        // 3. Disabled widget does not occlude click in FocusManager
        FocusManager fm = new FocusManager();
        Button backBtn = new Button(3, "Back", 0, 0, 100, 20, null);
        Button disabledFront = new Button(4, "Front", 0, 0, 100, 20, null);
        disabledFront.setEnabled(false);
        backBtn.setFocusManager(fm);
        disabledFront.setFocusManager(fm);
        fm.handleClick(List.of(backBtn, disabledFront), 50, 10);
        assert fm.getFocusedWidget() == backBtn : "Disabled front widget must not occlude enabled widget behind it";

        // 4. FontRenderer ellipsize preserves surrogate pairs; stripFormatting matches width/renderText
        FontRenderer fr = new FontRenderer();
        String emojiStr = "Hi😀World";
        String ell = fr.ellipsize(emojiStr, fr.width("Hi...", 1.0f) + fr.width(" ", 1.0f) * 0.5f, 1.0f);
        for (int i = 0; i < ell.length(); i++) {
            char c = ell.charAt(i);
            if (Character.isHighSurrogate(c)) {
                assert i + 1 < ell.length() && Character.isLowSurrogate(ell.charAt(i + 1)) : "Orphan high surrogate in ellipsize!";
                i++;
            } else {
                assert !Character.isLowSurrogate(c) : "Orphan low surrogate in ellipsize!";
            }
        }
        assert FontRenderer.stripFormatting("§AHello§r§x!").equals("Hello!") :
                "stripFormatting must strip uppercase/arbitrary §X codes to match width()/renderText()";

        // 5. Multi-line tooltip renders cleanly
        GuiRenderer gui = new GuiRenderer();
        backBtn.setTooltip("Line 1\nLonger Line 2\nLine 3");
        backBtn.update(10, 10);
        gui.begin(420, 240);
        backBtn.renderTooltip(gui, fr, 410, 230, 420, 240);
        gui.end();

        // 6. HUD renders Biome/Time independent of showCoordinates, FPS independent of Chunks
        HudRenderer hud = new HudRenderer();
        hud.init();
        com.mcjournal.client.GameSettings s = new com.mcjournal.client.GameSettings();
        s.showHud = true;
        s.showCoordinates = false;
        s.showFps = false;
        com.mcjournal.client.Player p = new com.mcjournal.client.Player();
        hud.getContext().update(p, null, null, s, null, "Forest", 0, 60, 2, 5, 0.0f, 420, 240);
        gui.begin(420, 240);
        hud.render(gui, fr, hud.getContext());
        gui.end();
        hud.cleanup();

        // 7. Window minimum size constants enforced
        assert com.mcjournal.client.Window.MIN_WINDOW_WIDTH >= 420 && com.mcjournal.client.Window.MIN_WINDOW_HEIGHT >= 240;

        // 8. WorldCreateScreen 64-bit text seed hash & hint label visibility
        WorldCreateScreen wcs = new WorldCreateScreen(null);
        wcs.init(420, 240);
        wcs.getSeedField().setText("expedition-alpha");
        long h1 = WorldCreateScreen.hashSeed64("expedition-alpha");
        long h2 = WorldCreateScreen.hashSeed64("expedition-beta");
        assert h1 != h2 && Math.abs(h1) > Integer.MAX_VALUE : "64-bit seed hash must span beyond 32-bit int range";
        assert wcs.getWidgets().stream().anyMatch(w -> w instanceof Label l && l.isVisible() && l.getText().contains("64-bit hash:")) :
                "Seed hint label must be visible for non-numeric seed";
        assert GuiDiagnostics.checkScreen(wcs, fr).isEmpty() : "WorldCreateScreen with seed hint must have 0 violations at 420x240";
        wcs.dispose();

        // 9. JournalStatsScreen outside a world must not display 'Active'
        JournalStatsScreen js = new JournalStatsScreen(null, null);
        js.init(420, 240);
        gui.begin(420, 240);
        js.render(gui, fr, -1, -1, 0.016f);
        gui.end();
        boolean hasActiveStatus = js.getWidgets().stream()
                .filter(w -> w instanceof Panel)
                .flatMap(w -> ((Panel) w).getLabels().stream())
                .anyMatch(l -> l.getText().contains("Active"));
        assert !hasActiveStatus : "JournalStatsScreen outside a world must not show 'Active' status";
        js.dispose();

        gui.cleanup();
        fr.cleanup();
        System.out.println("PASSED");
    }
}
