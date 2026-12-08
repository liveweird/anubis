import { SegmentedControl } from "@mantine/core";
import { useTranslation } from "react-i18next";
import { asSupportedLanguage, NATIVE_LANGUAGE_NAMES, SUPPORTED_LANGUAGES } from "../i18n";

const OPTIONS = SUPPORTED_LANGUAGES.map((lang) => ({ value: lang, label: NATIVE_LANGUAGE_NAMES[lang] }));

/** The device's language, one click away on the sign-in card and in the account menu (the choice is kept in `anubis.lang`). */
export default function LanguageSwitcher({ fullWidth }: { fullWidth?: boolean }) {
  const { t, i18n } = useTranslation();
  return (
    <SegmentedControl
      size="xs"
      fullWidth={fullWidth}
      aria-label={t("common.language.label")}
      data={OPTIONS}
      value={asSupportedLanguage(i18n.resolvedLanguage)}
      onChange={(lang) => void i18n.changeLanguage(lang)}
    />
  );
}
