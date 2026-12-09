import { Stack, Text } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { Acceptance } from "../api/runs";
import { baselineMove, formatAge, formatInstant } from "../utils/report";

/**
 * Who moved a ratchet's baseline, as far as the store knows: when (relative to `now`, the page's own clock reading, and the exact instant beside it), from which value
 * to which, and why. The reason is the user's own text, so it is rendered as text, never as markdown, with its line breaks kept.
 */
export default function AcceptanceNote({ acceptance, now }: { acceptance: Acceptance; now: number }) {
  const { t, i18n } = useTranslation();
  // A clock that is behind the store's must not say "in 2 minutes" of something already done.
  const age = Date.parse(acceptance.acceptedAt) > now ? t("runs.accepted.justNow") : formatAge(acceptance.acceptedAt, i18n.language, now);
  return (
    <Stack gap={2} mt={4}>
      <Text size="xs" c="dimmed">
        {t("runs.accepted.label")}{" "}
        <time dateTime={acceptance.acceptedAt}>{age}</time>
        {` (${formatInstant(acceptance.acceptedAt)})`}
        {" · "}
        {baselineMove(acceptance.oldValue, acceptance.newValue, i18n.language, t("runs.accepted.noBaseline"))}
      </Text>
      <Text size="xs" style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
        {`${t("runs.accepted.reason")}: ${acceptance.reason}`}
      </Text>
    </Stack>
  );
}
