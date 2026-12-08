import { createTheme, type CSSVariablesResolver } from "@mantine/core";

// Inter is bundled (via @fontsource-variable/inter, imported in main.tsx) so it loads same-origin
// and satisfies the CSP `font-src 'self'`; the system stack is the fallback (e.g. in tests).
const sans =
  "'Inter Variable', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif";

// The brand colour is Mantine's own teal (no custom palette to maintain). White text on shade 8 is 5.3:1 and on shade 9 7.6:1,
// past AA for a filled button in either scheme.
export const theme = createTheme({
  primaryColor: "teal",
  primaryShade: { light: 8, dark: 9 },
  fontFamily: sans,
  headings: { fontFamily: sans, fontWeight: "600" },
  defaultRadius: "md",
  // Honour the OS "reduce motion" preference in every Mantine transition.
  respectReducedMotion: true,
});

// Mantine's dimmed text is gray-6 on the light body (3.3:1) and dark-2 on the dark one (4.0:1): short of AA for the small secondary lines
// the pages are full of, and a stale overview cell (opacity 0.8) is lower still. One step darker in the light scheme, one lighter in the dark
// one: gray-7 is 8.2:1 on white, dark-1 7.8:1 on the dark body. Handed to MantineProvider (main.tsx and the tests' render).
export const cssVariablesResolver: CSSVariablesResolver = () => ({
  variables: {},
  light: { "--mantine-color-dimmed": "var(--mantine-color-gray-7)" },
  dark: { "--mantine-color-dimmed": "var(--mantine-color-dark-1)" },
});
