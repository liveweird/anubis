import { useEffect } from "react";
import { Stack, Text, Title } from "@mantine/core";
import { useTranslation } from "react-i18next";
import { CHANGELOG } from "../changelog/entries";
import MarkdownView from "../components/MarkdownView";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import { markChangelogSeen } from "../hooks/useChangelogSeen";
import classes from "./Changelog.module.css";

/** `/changelog`: every release, newest first, in the reader's language. Opening it marks the current version seen, which clears the what's-new cue. */
export default function Changelog() {
  const { t, i18n } = useTranslation();
  useDocumentTitle(t("changelog.title"));
  // Changelog bodies are authored release CONTENT, deliberately not tied to the UI language set: entries carry hand-written EN + PL only, and
  // any other shipped UI language would read the English body (retro-translating every release per new language will never happen).
  const bodyLang = i18n.resolvedLanguage === "pl" ? "pl" : "en";

  useEffect(() => {
    markChangelogSeen();
  }, []);

  return (
    <Stack gap="lg" className={classes.page}>
      <Title order={1} size="h2">{t("changelog.title")}</Title>
      <ol role="list" className={classes.releases} data-tour="release-history">
        {CHANGELOG.map((entry) => (
          <li key={entry.version} className={classes.release}>
            <header className={classes.releaseHeader}>
              <Title order={2} size="h4">v{entry.version}</Title>
              <Text component="time" dateTime={entry.date} size="xs" c="dimmed">{entry.date}</Text>
            </header>
            <div className={classes.notes}><MarkdownView>{entry[bodyLang]}</MarkdownView></div>
          </li>
        ))}
      </ol>
    </Stack>
  );
}
