package com.mcjournal.client.gui;

import java.util.ArrayList;
import java.util.List;

/**
 * Diagnostic tool to verify that all screen widgets and text elements remain strictly
 * within screen bounds (x >= 0, y >= 0, x + w <= screenW, y + h <= screenH) and
 * do not unintentionally intersect with neighboring sibling elements.
 */
public class GuiDiagnostics {

    public static boolean ENABLED = false;

    public record ElementBounds(String id, String label, int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }

        public boolean intersects(ElementBounds other) {
            return this.x < other.right() && this.right() > other.x
                    && this.y < other.bottom() && this.bottom() > other.y;
        }
    }

    public static class Violation {
        public final String screenName;
        public final String type; // "OUT_OF_BOUNDS" or "OVERLAP"
        public final String message;
        public final ElementBounds elemA;
        public final ElementBounds elemB;

        public Violation(String screenName, String type, String message, ElementBounds elemA, ElementBounds elemB) {
            this.screenName = screenName;
            this.type = type;
            this.message = message;
            this.elemA = elemA;
            this.elemB = elemB;
        }

        @Override
        public String toString() {
            return "[" + screenName + "] " + type + ": " + message;
        }
    }

    /**
     * Inspects a screen for element bounds containment and mutual overlap violations.
     *
     * @param screen Screen instance to inspect
     * @param font   FontRenderer for estimating text dimensions
     * @return List of detected layout violations (empty if layout is clean)
     */
    public static List<Violation> checkScreen(Screen screen, FontRenderer font) {
        List<Violation> violations = new ArrayList<>();
        if (screen == null) return violations;

        String screenName = screen.getClass().getSimpleName();
        int screenW = screen.getWidth();
        int screenH = screen.getHeight();

        List<ElementBounds> elements = new ArrayList<>();

        // 1. Collect all registered widgets (clamping scrolled ListRows to viewport clip bounds)
        int widgetIdx = 0;
        for (Widget w : screen.getWidgets()) {
            if (!w.isVisible()) continue;
            widgetIdx++;
            String label = (w instanceof Button btn) ? btn.getText() :
                    (w instanceof TextField tf) ? ("Field:" + tf.getPlaceholder()) :
                    (w instanceof Label lbl) ? ("Label:" + lbl.getText()) :
                    w.getClass().getSimpleName();
            int wx = Math.round(w.getX());
            int wy = Math.round(w.getY());
            int ww = Math.round(w.getWidth());
            int wh = Math.round(w.getHeight());
            if (screen instanceof WorldSelectScreen wss && w instanceof ListRow) {
                int clipTop = wss.getCardY();
                int clipBottom = wss.getListBottomY();
                int clippedTop = Math.max(wy, clipTop);
                int clippedBottom = Math.min(wy + wh, clipBottom);
                if (clippedBottom <= clippedTop) continue;
                wy = clippedTop;
                wh = clippedBottom - clippedTop;
            } else if (screen instanceof JournalStatsScreen jss && w instanceof ListRow) {
                int clipTop = jss.getListY();
                int clipBottom = jss.getListBottomY();
                int clippedTop = Math.max(wy, clipTop);
                int clippedBottom = Math.min(wy + wh, clipBottom);
                if (clippedBottom <= clippedTop) continue;
                wy = clippedTop;
                wh = clippedBottom - clippedTop;
            }
            elements.add(new ElementBounds("widget-" + widgetIdx, label, wx, wy, ww, wh));
        }

        // 2. Fallback bounds only for screens that have not registered equivalent Label/Panel/ListRow/CycleButton widgets
        boolean hasTitleWidget = false;
        boolean hasPanelWidget = false;
        boolean hasCycleWidget = false;
        boolean hasRowWidget = false;
        for (Widget w : screen.getWidgets()) {
            if (!w.isVisible()) continue;
            if (w instanceof Label lbl && (Math.round(lbl.getY()) <= GuiLayout.TITLE_Y + 4
                    || (screen instanceof EscapeMenuScreen && "Game Menu".equals(lbl.getText())))) {
                hasTitleWidget = true;
            } else if (w instanceof Panel) {
                hasPanelWidget = true;
            } else if (w instanceof CycleButton<?>) {
                hasCycleWidget = true;
            } else if (w instanceof ListRow) {
                hasRowWidget = true;
            }
        }

        if (screen instanceof WorldSelectScreen wss) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                float titleW = font != null ? font.width("Select World", TextStyle.TITLE) : 140;
                int titleX = Math.round((screenW - titleW) / 2.0f);
                elements.add(new ElementBounds("header-title", "Select World", titleX, 8, Math.round(titleW), titleH));
            }
            if (!hasRowWidget) {
                elements.add(new ElementBounds("world-card", "World Card", wss.getCardX(), wss.getCardY(), wss.getCardW(), wss.getCardH()));
            }
        } else if (screen instanceof WorldCreateScreen wcs) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                float titleW = font != null ? font.width("Create New World", TextStyle.TITLE) : 160;
                int titleX = Math.round((screenW - titleW) / 2.0f);
                elements.add(new ElementBounds("header-title", "Create New World", titleX, 8, Math.round(titleW), titleH));
            }
            if (!hasPanelWidget && !hasCycleWidget) {
                int labelH = font != null ? Math.round(font.getLineHeight(TextStyle.BODY)) : 10;
                int nameW = measureFallbackLabelWidth(font, "World Name", TextStyle.BODY);
                int seedW = measureFallbackLabelWidth(font, "World Seed", TextStyle.BODY);
                elements.add(new ElementBounds("lbl-name", "World Name", wcs.getFormX(), wcs.getNameLabelY(), nameW, labelH));
                elements.add(new ElementBounds("lbl-seed", "World Seed", wcs.getFormX(), wcs.getSeedLabelY(), seedW, labelH));
                elements.add(new ElementBounds("card-mode", "Game Mode Card", wcs.getFormX(), wcs.getCard1Y(), wcs.getFormW(), wcs.getCardH()));
                elements.add(new ElementBounds("card-type", "World Type Card", wcs.getFormX(), wcs.getCard2Y(), wcs.getFormW(), wcs.getCardH()));
            }
        } else if (screen instanceof WorldEditScreen wes) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                float titleW = font != null ? font.width("Edit World", TextStyle.TITLE) : 100;
                int titleX = Math.round((screenW - titleW) / 2.0f);
                elements.add(new ElementBounds("header-title", "Edit World", titleX, GuiLayout.TITLE_Y, Math.round(titleW), titleH));
            }
            if (!hasPanelWidget) {
                int labelH = font != null ? Math.round(font.getLineHeight(TextStyle.BODY)) : 10;
                int nameW = measureFallbackLabelWidth(font, "World Name", TextStyle.BODY);
                elements.add(new ElementBounds("lbl-name", "World Name", wes.getFormX(), wes.getNameLabelY(), nameW, labelH));
                elements.add(new ElementBounds("world-card", "World Info Card", wes.getFormX(), wes.getCardY(), wes.getFormW(), wes.getCardH()));
            }
        } else if (screen instanceof TitleScreen ts) {
            int logoW = Math.min(260, screenW - 20);
            int logoH = Math.round(logoW * ts.getLogoRenderer().getAspectRatio());
            int logoX = GuiLayout.centerX(screenW, logoW);
            int logoY = Math.max(8, screenH / 2 - 90);
            if (logoW > 0 && logoH > 0) {
                elements.add(new ElementBounds("title-logo", "Journal-MC Logo", logoX, logoY, logoW, Math.max(1, logoH - 4)));
            }
        } else if (screen instanceof OptionsScreen) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                int titleW = measureFallbackLabelWidth(font, "Video Settings & Options", TextStyle.TITLE);
                elements.add(new ElementBounds("header-title", "Video Settings & Options", GuiLayout.centerX(screenW, titleW), 6, titleW, titleH));
            }
        } else if (screen instanceof EscapeMenuScreen) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                int titleW = measureFallbackLabelWidth(font, "Game Menu", TextStyle.TITLE);
                int startY = Math.max(46, screenH / 2 - 56);
                elements.add(new ElementBounds("header-title", "Game Menu", GuiLayout.centerX(screenW, titleW), Math.max(14, startY - 28), titleW, titleH));
            }
        } else if (screen instanceof JournalStatsScreen) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                int titleW = measureFallbackLabelWidth(font, "Journal & Statistics", TextStyle.TITLE);
                elements.add(new ElementBounds("header-title", "Journal & Statistics", GuiLayout.centerX(screenW, titleW), 8, titleW, titleH));
            }
        } else if (screen instanceof ConfirmScreen cs) {
            if (!hasTitleWidget) {
                int titleH = font != null ? Math.round(font.getLineHeight(TextStyle.TITLE)) : 20;
                int titleW = measureFallbackLabelWidth(font, cs.getTitle(), TextStyle.TITLE);
                elements.add(new ElementBounds("header-title", cs.getTitle(), GuiLayout.centerX(screenW, titleW), GuiLayout.TITLE_Y, titleW, titleH));
            }
        }

        // 3. Containment check: x >= 0, y >= 0, x + w <= screenW, y + h <= screenH
        for (ElementBounds elem : elements) {
            if (elem.x < 0 || elem.y < 0 || elem.right() > screenW || elem.bottom() > screenH) {
                violations.add(new Violation(
                        screenName,
                        "OUT_OF_BOUNDS",
                        "Element " + elem.id + " ('" + elem.label + "') [" + elem.x + "," + elem.y + " " + elem.width + "x" + elem.height + "] exceeds screen bounds [" + screenW + "x" + screenH + "]",
                        elem,
                        null
                ));
            }
        }

        // 4. Pairwise intersection check
        for (int i = 0; i < elements.size(); i++) {
            for (int j = i + 1; j < elements.size(); j++) {
                ElementBounds a = elements.get(i);
                ElementBounds b = elements.get(j);
                if (a.intersects(b)) {
                    violations.add(new Violation(
                            screenName,
                            "OVERLAP",
                            "Element " + a.id + " ('" + a.label + "') [" + a.x + "," + a.y + " " + a.width + "x" + a.height + "] overlaps "
                                    + b.id + " ('" + b.label + "') [" + b.x + "," + b.y + " " + b.width + "x" + b.height + "]",
                            a,
                            b
                    ));
                }
            }
        }

        if (ENABLED && !violations.isEmpty()) {
            for (Violation v : violations) {
                System.err.println("[GuiDiagnostics] " + v);
            }
        }

        return violations;
    }

    private static int measureFallbackLabelWidth(FontRenderer font, String text, TextStyle style) {
        if (text == null || text.isEmpty()) return 0;
        if (font != null) {
            return Math.max(1, Math.round(font.width(text, style)));
        }
        float scale = (style != null) ? style.getScale() : 1.0f;
        return Math.max(1, Math.round(text.length() * 6.0f * scale));
    }
}
