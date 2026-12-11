import { describe, expect, test } from "vitest";
import { DEFAULT_THEME, mergeMantineTheme } from "@mantine/core";
import { cssVariablesResolver, theme } from "./theme";

describe("theme", () => {
  test("the brand colour is teal, shade 9 in both schemes: white on it and it on white pass AA (5.0:1), shade 8 does not (3.95:1)", () => {
    expect(theme.primaryColor).toBe("teal");
    expect(theme.primaryShade).toEqual({ light: 9, dark: 9 });
    expect(mergeMantineTheme(DEFAULT_THEME, theme).colors.teal[9]).toBe("#087f5b");
  });

  test("dimmed text is one step stronger than Mantine's default in each scheme, so it keeps AA contrast on either body", () => {
    const resolved = cssVariablesResolver(mergeMantineTheme(DEFAULT_THEME, theme));

    expect(resolved.light["--mantine-color-dimmed"]).toBe("var(--mantine-color-gray-7)");
    expect(resolved.dark["--mantine-color-dimmed"]).toBe("var(--mantine-color-dark-1)");
    expect(resolved.variables).toEqual({});
  });
});
