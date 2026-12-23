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
import {
  materialYouPaletteToMobileThemeVariables,
  readSystemColorPalettes,
} from "../../ui/materialYou.ts";
import { type Theme, useTheme } from "../../ui/theme.ts";

// By app theme, which is a new object once the wallpaper changes Material You's colors.
const cache = new WeakMap<Theme, HtmlRenderTheme>();

/**
 * apps/mobile's mobileHtmlRenderTheme: the app theme as CSS variables for HTML renders and MCP
 * apps. WebViews cannot load bundled fonts, so it uses system stacks.
 * One object per theme, so a changed identity means a changed theme.
 */
function themeFor(appTheme: Theme): HtmlRenderTheme {
  const { id: themeId, appearance } = appTheme;
  let theme = cache.get(appTheme);
  if (theme === undefined) {
    const systemPalette =
      themeId === "material-you" ? (readSystemColorPalettes()?.[appearance] ?? null) : null;
    const builtinId = themeId === "material-you" ? DEFAULT_MOBILE_THEME_ID : themeId;
    const baseVariables = getMobileThemeVariables(builtinId, appearance);
    const variables = systemPalette
      ? materialYouPaletteToMobileThemeVariables(systemPalette, appearance, baseVariables)
      : baseVariables;
    const canvas = variables["--color-screen"];
    const baseColors = getMobileThemeColors(builtinId, appearance);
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
  return themeFor(useTheme());
}
