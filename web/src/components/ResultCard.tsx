import { Group, Paper, Text, Title, UnstyledButton } from "@mantine/core";
import { IconChevronDown, IconChevronRight } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import type { ResultSummary } from "../api/runs";
import { cardId, formatNumber, scoreDelta, shortCommit } from "../utils/report";
import ResultDetailPanel from "./ResultDetailPanel";
import VerdictBadge from "./VerdictBadge";
import { BAD_TEXT, GOOD_TEXT } from "../tones";

/** The change since the last kept score, in the words and signs of the 6.9 message; nothing without a score or an earlier one. */
function Delta({ score, previousScore }: { score: number | null; previousScore: number | null }) {
  const { t, i18n } = useTranslation();
  const delta = scoreDelta(score, previousScore);
  if (delta === null) return null;
  if (delta === 0) return <Text size="sm" c="dimmed">{t("runs.card.deltaNone")}</Text>;
  const amount = formatNumber(Math.abs(delta), i18n.language);
  return delta < 0 ? (
    <Text size="sm" c={BAD_TEXT}>{t("runs.card.deltaDown", { amount })}</Text>
  ) : (
    <Text size="sm" c={GOOD_TEXT}>{t("runs.card.deltaUp", { amount })}</Text>
  );
}

/**
 * One result of a run. Its element id is `<repoName>/<pack>`, the fragment the evidence links carry (`#hammurabi/buildtime.v0`),
 * so a link lands on its card; the card's own button opens its detail, which is read only then.
 */
export default function ResultCard({ result, open, onToggle }: { result: ResultSummary; open: boolean; onToggle: () => void }) {
  const { t, i18n } = useTranslation();
  const id = cardId(result);
  const panelId = `result-${result.id}-detail`;
  return (
    <Paper component="article" id={id} withBorder p="md" aria-label={id}>
      <Group justify="space-between" wrap="wrap" gap="sm">
        <Title order={2} size="h4">
          <UnstyledButton onClick={onToggle} aria-expanded={open} aria-controls={open ? panelId : undefined}>
            <Group gap={6} wrap="nowrap">
              {open ? <IconChevronDown size={16} aria-hidden /> : <IconChevronRight size={16} aria-hidden />}
              <span>{id}</span>
            </Group>
          </UnstyledButton>
        </Title>
        <Group gap="sm" wrap="wrap">
          <VerdictBadge verdict={result.verdict} />
          <Text size="sm">
            {result.score === null ? t("runs.card.noScore") : t("runs.card.score", { score: formatNumber(result.score, i18n.language) })}
          </Text>
          <Delta score={result.score} previousScore={result.previousScore} />
          {result.commit !== null && (
            <Text size="sm" c="dimmed" ff="monospace">
              {t("runs.card.commit", { commit: shortCommit(result.commit) })}
            </Text>
          )}
        </Group>
      </Group>
      {open && (
        <div id={panelId} role="region" aria-label={t("runs.card.detailLabel", { name: id })} style={{ marginTop: "var(--mantine-spacing-md)" }}>
          <ResultDetailPanel result={result} />
        </div>
      )}
    </Paper>
  );
}
