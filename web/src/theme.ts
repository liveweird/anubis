import { createTheme } from "@mantine/core";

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
