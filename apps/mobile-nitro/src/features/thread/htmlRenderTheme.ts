import { useAtomValue } from "@effect/atom-react";
import {
  HTML_RENDER_DEFAULT_FONTS,
  htmlRenderTheme,
  type HtmlRenderTheme,
} from "@t3tools/shared/htmlRender";
import {
  DEFAULT_MOBILE_THEME_ID,
  getMobileThemeColors,
  getMobileThemeVariables,
  nativeColors,
} from "@t3tools/shared/mobileTheme";
import type { ThemeDefinition } from "@t3tools/shared/themePalettes";
import { preferencesAtom } from "../../state/preferences.ts";
import {
  materialYouPaletteToMobileThemeVariables,
  readSystemColorPalettes,
} from "../../ui/materialYou.ts";
import { type Theme, useTheme } from "../../ui/theme.ts";

// By app theme, which is a new object once an added theme is edited or the wallpaper changes
// Material You's colors.
const cache = new WeakMap<Theme, HtmlRenderTheme>();

/**
 * apps/mobile's mobileHtmlRenderTheme: the app theme as CSS variables for HTML renders and MCP
 * apps. WebViews cannot load bundled fonts, so it uses system stacks.
 * One object per theme, so a changed identity means a changed theme.
 */
function themeFor(
  appTheme: Theme,
  customThemes: ReadonlyArray<ThemeDefinition>,
): HtmlRenderTheme {
  const { id: themeId, appearance } = appTheme;
  let theme = cache.get(appTheme);
  if (theme === undefined) {
    const systemPalette =
      themeId === "material-you" ? (readSystemColorPalettes()?.[appearance] ?? null) : null;
    const paletteId = themeId === "material-you" ? DEFAULT_MOBILE_THEME_ID : themeId;
    const baseVariables = getMobileThemeVariables(paletteId, appearance, customThemes);
    const variables = systemPalette
      ? materialYouPaletteToMobileThemeVariables(systemPalette, appearance, baseVariables)
      : baseVariables;
    const canvas = variables["--color-screen"];
    const baseColors = getMobileThemeColors(paletteId, appearance, customThemes);
    const colors = systemPalette
      ? {
          ...baseColors,
          background: variables["--color-screen"],
          foreground: variables["--color-foreground"],
          muted: variables["--color-subtle"],
          mutedForeground: variables["--color-foreground-muted"],
          border: variables["--color-border"],
          card: variables["--color-card"],
          primary: variables["--color-primary"],
          primaryForeground: variables["--color-primary-foreground"],
        }
      : baseColors;
    theme = htmlRenderTheme(
      { ...nativeColors(colors), canvas },
      appearance,
      HTML_RENDER_DEFAULT_FONTS,
    );
    cache.set(appTheme, theme);
  }
  return theme;
}

export function useHtmlRenderTheme(): HtmlRenderTheme {
  const customThemes = useAtomValue(preferencesAtom, (preferences) => preferences.customThemes);
  return themeFor(useTheme(), customThemes);
}
