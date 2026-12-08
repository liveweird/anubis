import { describe, expect, test } from "vitest";
import i18n, { asSupportedLanguage, NATIVE_LANGUAGE_NAMES, SUPPORTED_LANGUAGES } from "./i18n";

describe("i18n", () => {
  test("every supported language names itself", () => {
    expect(SUPPORTED_LANGUAGES.map((lang) => NATIVE_LANGUAGE_NAMES[lang])).toEqual(["English", "Polski"]);
  });

  test("asSupportedLanguage narrows to a shipped language, English otherwise", () => {
    expect(asSupportedLanguage("pl")).toBe("pl");
    expect(asSupportedLanguage("en")).toBe("en");
    expect(asSupportedLanguage("de")).toBe("en");
    expect(asSupportedLanguage(undefined)).toBe("en");
  });

  test("a language switch reaches the document's lang attribute, and Polish bundles are assembled from their folder", async () => {
    await i18n.changeLanguage("pl");
    expect(document.documentElement.lang).toBe("pl");
    expect(i18n.t("auth.signIn")).toBe("Zaloguj się");

    await i18n.changeLanguage("en");
    expect(document.documentElement.lang).toBe("en");
    expect(i18n.t("auth.signIn")).toBe("Sign in");
  });

  test("a regional tag maps to its language", async () => {
    await i18n.changeLanguage("pl-PL");
    expect(i18n.t("appShell.signOut")).toBe("Wyloguj");
    await i18n.changeLanguage("en");
  });
});
