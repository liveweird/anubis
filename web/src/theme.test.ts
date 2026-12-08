import { describe, expect, test } from "vitest";
import { DEFAULT_THEME, mergeMantineTheme } from "@mantine/core";
import { cssVariablesResolver, theme } from "./theme";

describe("theme", () => {
  test("the brand colour is teal, a shade darker in the light scheme", () => {
    expect(theme.primaryColor).toBe("teal");
    expect(theme.primaryShade).toEqual({ light: 8, dark: 9 });
  });

  test("dimmed text is one step stronger than Mantine's default in each scheme, so it keeps AA contrast on either body", () => {
    const resolved = cssVariablesResolver(mergeMantineTheme(DEFAULT_THEME, theme));

    expect(resolved.light["--mantine-color-dimmed"]).toBe("var(--mantine-color-gray-7)");
    expect(resolved.dark["--mantine-color-dimmed"]).toBe("var(--mantine-color-dark-1)");
    expect(resolved.variables).toEqual({});
  });
});
