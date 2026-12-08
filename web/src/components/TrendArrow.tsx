import { Text } from "@mantine/core";
import { IconArrowDownRight, IconArrowRight, IconArrowUpRight } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { formatNumber, scoreDelta } from "../utils/report";
import { BAD_TEXT, GOOD_TEXT } from "../tones";

/**
 * The change since the last kept score as an arrow (up, down, level), one image that says it in the words of the result card
 * ("−25 since last"); nothing without a score or an earlier one. The shape carries the meaning, the colour only backs it.
 */
export default function TrendArrow({ score, previousScore }: { score: number | null; previousScore: number | null }) {
  const { t, i18n } = useTranslation();
  const delta = scoreDelta(score, previousScore);
  if (delta === null) return null;
  const amount = formatNumber(Math.abs(delta), i18n.language);
  const [Icon, color, label] =
    delta === 0
      ? ([IconArrowRight, "dimmed", t("runs.card.deltaNone")] as const)
      : delta < 0
        ? ([IconArrowDownRight, BAD_TEXT, t("runs.card.deltaDown", { amount })] as const)
        : ([IconArrowUpRight, GOOD_TEXT, t("runs.card.deltaUp", { amount })] as const);
  return (
    <Text component="span" c={color} role="img" aria-label={label} title={label} lh={0}>
      <Icon size={18} aria-hidden />
    </Text>
  );
}
