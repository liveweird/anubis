import { Text, type TextProps } from "@mantine/core";
import { Link as RouterLink } from "react-router-dom";
import { useTranslation } from "react-i18next";
import { APP_VERSION } from "../changelog/version";

/**
 * The release's version, `v0.25.0`, in the sidebar's foot: a link to the changelog (Adder's stamp, version only: the SPA's build defines
 * no commit or time). `current` marks it while the changelog is open, with `aria-current`, like the navigation links above it.
 */
export default function VersionStamp({ to, current, onNavigate, ...props }: TextProps & { to: string; current: boolean; onNavigate: () => void }) {
  const { t } = useTranslation();
  return (
    <Text
      component={RouterLink}
      to={to}
      td="none"
      size="xs"
      c="dimmed"
      title={t("changelog.openChangelog")}
      aria-current={current ? "page" : undefined}
      onClick={onNavigate}
      {...props}
    >
      {`v${APP_VERSION}`}
    </Text>
  );
}
