import { type ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { Center, Group, Paper, Stack, Title } from "@mantine/core";
import { useDocumentTitle } from "../hooks/useDocumentTitle";
import BrandLogo from "./BrandLogo";
import LanguageSwitcher from "./LanguageSwitcher";

interface Props {
  /** The dimmed sub-heading under the brand block (e.g. "Sign in"). */
  title: string;
  children: ReactNode;
}

/** The scaffold of the signed-out page (Login): a lifted card with the brand lockup, a dimmed page title and the language switch underneath. */
export default function AuthCard({ title, children }: Props) {
  const { t } = useTranslation();
  useDocumentTitle(title);

  return (
    <Center h="100vh" p="md">
      <Stack gap="sm">
        <Paper shadow="lg" p="xl" radius="lg" w={384} maw="100%" withBorder>
          <Stack>
            <Stack align="center" gap="xs">
              <BrandLogo size={48} />
              <Title order={1} size="h2">{t("appShell.brand")}</Title>
            </Stack>
            <Title order={2} ta="center" c="dimmed" fw={500} size="h4">
              {title}
            </Title>
            {children}
          </Stack>
        </Paper>
        <Group justify="center">
          <LanguageSwitcher />
        </Group>
      </Stack>
    </Center>
  );
}
