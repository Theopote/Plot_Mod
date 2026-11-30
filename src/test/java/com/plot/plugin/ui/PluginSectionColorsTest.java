package com.plot.plugin.ui;

import com.plot.ui.theme.UITheme;
import imgui.ImColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginSectionColorsTest {
    @Test
    void darkAndLightPalettesAreNonNullWithDistinctLevelAccents() {
        PluginSectionColors dark = PluginSectionColors.forTheme(true, UITheme.DARK_THEME);
        PluginSectionColors light = PluginSectionColors.forTheme(false, UITheme.LIGHT_THEME);
        assertNotNull(dark);
        assertNotNull(light);
        assertNotEquals(dark.surface, light.surface);
        assertNotEquals(dark.accentLevel0, dark.accentLevel1);
        assertNotEquals(dark.accentLevel1, dark.accentLevel2);
        assertNotEquals(light.accentLevel0, light.accentLevel2);
        assertNotEquals(dark.surface, dark.accentFor(PluginSectionCard.SectionTone.LEVEL_0));
        assertNotEquals(light.surface, light.border);
    }

    @Test
    void selectedStatesHaveReadableTextContrastInBothThemes() {
        assertReadableSelectedStates(UITheme.DARK_THEME);
        assertReadableSelectedStates(UITheme.LIGHT_THEME);
    }

    @Test
    void argbColorsAreConvertedToDrawListChannelOrder() {
        assertEquals(0xFF332211, PluginUiColors.argbToAbgr(0xFF112233));
    }

    @Test
    void selectableCardsUseThemeColorsWithReadableLabels() {
        for (UITheme.ThemeColors theme : new UITheme.ThemeColors[]{UITheme.DARK_THEME, UITheme.LIGHT_THEME}) {
            PluginSelectableCard.Colors colors = PluginSelectableCard.forTheme(theme);
            assertNotEquals(theme.text, colors.selectedText());
            assertTrue(contrastRatio(colors.text(), colors.surface()) >= 4.5);
            assertTrue(contrastRatio(colors.mutedText(), colors.surface()) >= 4.5);
            assertTrue(contrastRatio(colors.selectedText(), colors.selected()) >= 4.5);
            assertTrue(contrastRatio(colors.selectedBorder(), theme.panelBackground) >= 3.0);
        }
    }

    @Test
    void derivedColorsPreserveAbgrChannels() {
        UITheme.ThemeColors theme = new UITheme.ThemeColors();
        theme.panelBackground = ImColor.rgba(40, 80, 120, 255);
        theme.accent = ImColor.rgba(17, 34, 51, 255);
        theme.initialize();

        assertEquals(25, channel(theme.sliderGrabActive, 0));
        assertEquals(51, channel(theme.sliderGrabActive, 8));
        assertEquals(76, channel(theme.sliderGrabActive, 16));
        assertEquals(255, channel(theme.sliderGrabActive, 24));
    }

    @Test
    void derivedAndSurfaceColorsAreInitializedInBothThemes() {
        for (UITheme.ThemeColors theme : new UITheme.ThemeColors[]{UITheme.DARK_THEME, UITheme.LIGHT_THEME}) {
            assertNotEquals(0, theme.selectedText);
            assertNotEquals(0, theme.childBackground);
            assertNotEquals(0, theme.tableHeaderBackground);
            assertNotEquals(0, theme.tableRowBackgroundAlt);
            assertNotEquals(0, theme.textSelectedBackground);
            assertNotEquals(0, theme.tooltipBorder);
            assertNotEquals(theme.panelBackground, theme.controlBackground);
            assertNotEquals(theme.sliderGrab, theme.sliderGrabActive);
            assertTrue(contrastRatio(theme.text, theme.panelBackground) >= 4.5);
            assertTrue(contrastRatio(theme.tooltipText, theme.tooltipBackground) >= 4.5);
        }
    }

    private static void assertReadableSelectedStates(UITheme.ThemeColors theme) {
        assertTrue(contrastRatio(theme.selectedText, theme.buttonSelected) >= 4.5);
        assertTrue(contrastRatio(theme.selectedText, theme.buttonSelectedHovered) >= 4.5);
        assertTrue(contrastRatio(theme.selectedText, theme.buttonSelectedActive) >= 4.5);
    }

    private static double contrastRatio(int foreground, int background) {
        return contrastRatio(channel(foreground, 0), channel(foreground, 8), channel(foreground, 16),
            channel(background, 0), channel(background, 8), channel(background, 16));
    }

    private static int channel(int abgr, int shift) {
        return (abgr >>> shift) & 0xFF;
    }

    private static double contrastRatio(int fr, int fg, int fb, int br, int bg, int bb) {
        double foregroundLuminance = luminance(fr, fg, fb);
        double backgroundLuminance = luminance(br, bg, bb);
        double lighter = Math.max(foregroundLuminance, backgroundLuminance);
        double darker = Math.min(foregroundLuminance, backgroundLuminance);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double luminance(int r, int g, int b) {
        return 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b);
    }

    private static double linearize(int value) {
        double normalized = value / 255.0;
        return normalized <= 0.04045
            ? normalized / 12.92
            : Math.pow((normalized + 0.055) / 1.055, 2.4);
    }

    @Test
    void heightCacheStartsEmptyAndClearable() {
        PluginSectionCard.clearCachesForTests();
        assertNull(PluginSectionCard.measuredHeightForTests("##lamp_sec_pole"));
        assertNull(PluginSectionCard.openStateForTests("##lamp_sec_pole"));
    }
}
