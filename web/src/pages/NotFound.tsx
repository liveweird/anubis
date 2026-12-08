import { Anchor, Stack, Text, Title } from "@mantine/core";
import { useTranslation } from "react-i18next";
import { Link as RouterLink } from "react-router-dom";
import { OVERVIEW_PATH } from "../authStore";
import { useDocumentTitle } from "../hooks/useDocumentTitle";

/** The signed-in catch-all: an address nothing answers. */
export default function NotFound() {
  const { t } = useTranslation();
  useDocumentTitle(t("common.notFound.title"));
  return (
    <Stack>
      <Title order={1} size="h2">{t("common.notFound.title")}</Title>
      <Text>{t("common.notFound.message")}</Text>
      <Anchor component={RouterLink} to={OVERVIEW_PATH}>
        {t("common.notFound.toOverview")}
      </Anchor>
    </Stack>
  );
}
