package com.mcjournal.client.gui;

import com.mcjournal.client.MCJournalApp;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Modal confirmation dialog widget screen.
 * Used for irreversible actions such as world deletion, quitting without saving, etc.
 * Supports logical coordinates, keyboard navigation (Enter activates the focused button,
 * which defaults to Cancel in danger mode; Escape cancels), multi-line prompt messages,
 * and danger styling.
 */
public class ConfirmScreen extends Screen {
    private final String title;
    private final String message;
    private final String confirmText;
    private final String cancelText;
    private final boolean dangerMode;
    private final Runnable onConfirm;
    private final Runnable onCancel;
    private Label titleLabel;
    private Panel messageCard;
    private Button confirmBtn;
    private Button cancelBtn;

    public ConfirmScreen(MCJournalApp app, String title, String message, Runnable onConfirm, Runnable onCancel) {
        this(app, title, message, "Confirm", "Cancel", false, onConfirm, onCancel);
    }

    public ConfirmScreen(MCJournalApp app, String title, String message, String confirmText, String cancelText,
                         Runnable onConfirm, Runnable onCancel) {
        this(app, title, message, confirmText, cancelText, false, onConfirm, onCancel);
    }

    public ConfirmScreen(MCJournalApp app, String title, String message, String confirmText, String cancelText,
                         boolean dangerMode, Runnable onConfirm, Runnable onCancel) {
        super(app);
        this.title = title != null ? title : "Are you sure?";
        this.message = message != null ? message : "";
        this.confirmText = confirmText != null ? confirmText : "Confirm";
        this.cancelText = cancelText != null ? cancelText : "Cancel";
        this.dangerMode = dangerMode;
        this.onConfirm = onConfirm;
        this.onCancel = onCancel;
    }

    public ConfirmScreen(MCJournalApp app, String title, String message, Consumer<Boolean> callback) {
        this(app, title, message, "Confirm", "Cancel", false,
                () -> { if (callback != null) callback.accept(true); },
                () -> { if (callback != null) callback.accept(false); });
    }

    public ConfirmScreen(MCJournalApp app, String title, String message, boolean dangerMode, Consumer<Boolean> callback) {
        this(app, title, message, dangerMode ? "Delete" : "Confirm", "Cancel", dangerMode,
                () -> { if (callback != null) callback.accept(true); },
                () -> { if (callback != null) callback.accept(false); });
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    public String getTitle() {
        return title;
    }

    public String getMessage() {
        return message;
    }

    public boolean isDangerMode() {
        return dangerMode;
    }

    @Override
    public void init(int width, int height) {
        super.init(width, height);

        messageCard = new Panel(0, 0, 300, 48);
        addWidget(messageCard);

        titleLabel = new Label(title, 0, GuiLayout.TITLE_Y, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        confirmBtn = new Button(1, confirmText, 0, 0, 100, GuiLayout.ROW_HEIGHT, this::handleConfirm);
        addWidget(confirmBtn);

        cancelBtn = new Button(2, cancelText, 0, 0, 100, GuiLayout.ROW_HEIGHT, this::handleCancel);
        addWidget(cancelBtn);

        if (dangerMode) {
            focusManager.setFocus(cancelBtn);
        } else {
            focusManager.setFocus(confirmBtn);
        }

        layout();
    }

    @Override
    public void layout() {
        GuiLayout.Column col = GuiLayout.contentColumn(width, 320, GuiLayout.MARGIN);
        int btnH = GuiLayout.ROW_HEIGHT;
        int btnY = height - GuiLayout.BOTTOM_MARGIN;
        GuiLayout.ButtonSlot[] slots = GuiLayout.distributeRow(col.x, col.width, 2, 8);

        if (titleLabel != null) {
            titleLabel.setPosition(0, GuiLayout.TITLE_Y);
            titleLabel.setSize(width, 20);
        }

        if (messageCard != null) {
            int cardW = Math.min(Math.max(120, width - 24), 300);
            int cardH = Math.min(48, Math.max(24, height - 88));
            int cardX = (width - cardW) / 2;
            int cardY = 36 + Math.max(4, (height - 80 - cardH) / 2);
            messageCard.setPosition(cardX, cardY);
            messageCard.setSize(cardW, cardH);
        }

        if (confirmBtn != null) {
            confirmBtn.setPosition(slots[0].x(), btnY);
            confirmBtn.setSize(slots[0].width(), btnH);
        }

        if (cancelBtn != null) {
            cancelBtn.setPosition(slots[1].x(), btnY);
            cancelBtn.setSize(slots[1].width(), btnH);
        }
    }

    @Override
    public void onResize(int width, int height) {
        this.width = width;
        this.height = height;
        if (!isInitialized) {
            init(width, height, font);
        } else {
            layout();
        }
    }

    public void handleConfirm() {
        if (onConfirm != null) {
            onConfirm.run();
        } else if (app != null) {
            app.popScreen();
        }
    }

    public void handleCancel() {
        if (onCancel != null) {
            onCancel.run();
        } else if (app != null) {
            app.popScreen();
        }
    }

    private record StyledLine(String text, TextStyle style) {}

    private List<String> breakLongWord(String word, FontRenderer font, float maxLineWidth) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;
        while (i < word.length()) {
            int next = word.offsetByCodePoints(i, 1);
            String ch = word.substring(i, next);
            String test = current + ch;
            float testW = font != null ? font.getStringWidth(test, 1.0f) : (test.length() * 6.0f);
            if (current.length() > 0 && testW > maxLineWidth) {
                chunks.add(current.toString());
                current = new StringBuilder(ch);
            } else {
                current.append(ch);
            }
            i = next;
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private List<StyledLine> getStyledWrappedLines(FontRenderer font, float maxLineWidth) {
        List<StyledLine> result = new ArrayList<>();
        if (message == null || message.isEmpty()) return result;

        String[] paragraphs = message.split("\n", -1);
        for (int p = 0; p < paragraphs.length; p++) {
            String trimmed = paragraphs[p].trim();
            if (trimmed.isEmpty()) {
                result.add(new StyledLine("", TextStyle.BODY));
                continue;
            }

            String lower = trimmed.toLowerCase();
            TextStyle style;
            if (trimmed.startsWith("'")) {
                style = TextStyle.BODY.withColor(0xffe066);
            } else if (lower.contains("undone") || lower.contains("erase") || lower.contains("warning")
                    || lower.contains("cannot") || lower.contains("could not") || lower.contains("failed")) {
                style = TextStyle.CAPTION.withColor(dangerMode ? 0xff7777 : 0xaaaaaa);
            } else if (p == 0) {
                style = TextStyle.BODY;
            } else {
                style = TextStyle.BODY.withColor(0xdddddd);
            }

            float w = font != null ? font.getStringWidth(trimmed, 1.0f) : (trimmed.length() * 6.0f);
            if (w <= maxLineWidth) {
                result.add(new StyledLine(trimmed, style));
                continue;
            }

            String[] words = trimmed.split(" ");
            StringBuilder sb = new StringBuilder();
            for (String word : words) {
                float wordW = font != null ? font.getStringWidth(word, 1.0f) : (word.length() * 6.0f);
                if (wordW > maxLineWidth) {
                    if (sb.length() > 0) {
                        result.add(new StyledLine(sb.toString(), style));
                        sb = new StringBuilder();
                    }
                    for (String part : breakLongWord(word, font, maxLineWidth)) {
                        result.add(new StyledLine(part, style));
                    }
                } else if (sb.length() == 0) {
                    sb.append(word);
                } else {
                    String test = sb + " " + word;
                    float testW = font != null ? font.getStringWidth(test, 1.0f) : (test.length() * 6.0f);
                    if (testW <= maxLineWidth) {
                        sb.append(" ").append(word);
                    } else {
                        result.add(new StyledLine(sb.toString(), style));
                        sb = new StringBuilder(word);
                    }
                }
            }
            if (sb.length() > 0) {
                result.add(new StyledLine(sb.toString(), style));
            }
        }
        return result;
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        // 1. Background overlay & menu header/footer strips (consistent with all menu screens)
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.45f);
        gui.drawMenuHeaderFooterStrips(width, height, 36, 44);

        // 2. Sync dynamic wrapped lines & messageCard Panel geometry (clamped to content region)
        if (messageCard != null) {
            int padX = 24;
            int padY = 12;
            int lineGap = 6;
            int bodyH = (int) Math.round(font.getLineHeight(TextStyle.BODY));
            float maxAllowedTextW = Math.max(120.0f, Math.min(360.0f, width - 24 - padX * 2));
            List<StyledLine> lines = getStyledWrappedLines(font, maxAllowedTextW);

            int maxCardH = Math.max(padY * 2 + bodyH, height - 88);
            int maxLines = Math.max(1, (maxCardH - padY * 2 + lineGap) / (bodyH + lineGap));
            if (lines.size() > maxLines) {
                List<StyledLine> truncated = new ArrayList<>(lines.subList(0, maxLines));
                StyledLine last = truncated.get(maxLines - 1);
                String ellipsized = font.ellipsize(last.text() + "...", maxAllowedTextW, 1.0f);
                truncated.set(maxLines - 1, new StyledLine(ellipsized, last.style()));
                lines = truncated;
            }

            float maxLineW = 0.0f;
            for (StyledLine line : lines) {
                if (!line.text().isEmpty()) {
                    maxLineW = Math.max(maxLineW, font.getStringWidth(line.text(), 1.0f));
                }
            }

            int cardW = Math.min(width - 24, Math.max(300, (int) Math.ceil(maxLineW) + padX * 2));
            int cardX = (width - cardW) / 2;
            int cardH = padY * 2 + lines.size() * bodyH + Math.max(0, lines.size() - 1) * lineGap;
            int cardY = 36 + Math.max(4, (height - 80 - cardH) / 2);

            messageCard.setPosition(cardX, cardY);
            messageCard.setSize(cardW, cardH);
            messageCard.clearLabels();

            int textY = cardY + padY;
            float innerW = Math.max(20.0f, cardW - 16.0f);
            for (StyledLine line : lines) {
                if (!line.text().isEmpty()) {
                    Label lbl = new Label(line.text(), cardX + 8, textY, innerW, bodyH, line.style(), Label.Alignment.CENTER);
                    lbl.setEllipsize(true);
                    messageCard.addLabel(lbl);
                }
                textY += bodyH + lineGap;
            }
        }

        // 3. Render global widgets (messageCard Panel, titleLabel, Buttons, tooltips)
        super.render(gui, font, mouseX, mouseY, deltaTime);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                // If focused widget is a button, deliver to it; otherwise handleConfirm
                Widget focused = focusManager.getFocusedWidget();
                if (focused instanceof Button btn) {
                    btn.activate();
                } else {
                    handleConfirm();
                }
                return;
            } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                handleCancel();
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
}
