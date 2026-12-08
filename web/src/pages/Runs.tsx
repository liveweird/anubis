import { Stack, Text, Title } from "@mantine/core";
import { useTranslation } from "react-i18next";
import { useDocumentTitle } from "../hooks/useDocumentTitle";

/** The runs list's place in the shell; the paged table arrives with the run report (S10). */
export default function Runs() {
  const { t } = useTranslation();
  useDocumentTitle(t("runs.title"));
  return (
    <Stack>
      <Title order={2}>{t("runs.title")}</Title>
      <Text c="dimmed">{t("runs.placeholder")}</Text>
    </Stack>
  );
}
