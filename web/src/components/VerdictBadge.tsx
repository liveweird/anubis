import { Badge } from "@mantine/core";
import { useTranslation } from "react-i18next";
import type { Verdict } from "../api/runs";

const COLORS: Record<Verdict, string> = {
  PASS: "green",
  FAIL: "red",
  ERROR: "orange",
  NOT_APPLICABLE: "gray",
};

/** A verdict as a word (never colour alone), with how many results carried it when it counts a run's results. */
export default function VerdictBadge({ verdict, count }: { verdict: Verdict; count?: number }) {
  const { t } = useTranslation();
  const label = t(`runs.verdict.${verdict}`);
  return (
    <Badge variant="light" color={COLORS[verdict]}>
      {count === undefined ? label : `${count} ${label}`}
    </Badge>
  );
}
