import "@mantine/charts/styles.layer.css";
import { LineChart } from "@mantine/charts";
import { Box } from "@mantine/core";
import { useTranslation } from "react-i18next";

/** One point of the chart: when the result was kept, as the label of its place on the axis, and its score (null where it has none). */
export interface ScoreChartPoint {
  label: string;
  score: number | null;
}

/**
 * A pair's scores over time as one line, oldest first, a result without a score a gap in it (never a zero). A lazy chunk (the trend page
 * loads it with `lazy`): recharts never enters the main bundle. The picture is only an image to a screen reader, so `ariaLabel` says
 * the values in words; the table under it on the page holds every result.
 */
export default function ScoreTrendChart({ points, ariaLabel }: { points: ScoreChartPoint[]; ariaLabel: string }) {
  const { t } = useTranslation();
  return (
    <Box role="img" aria-label={ariaLabel} data-tour="trend-history">
      <LineChart
        h={220}
        data={points}
        dataKey="label"
        series={[{ name: "score", label: t("overview.pair.score"), color: "teal.7" }]}
        curveType="linear"
        connectNulls={false}
        withLegend={false}
        yAxisProps={{ domain: [0, 100] }}
      />
    </Box>
  );
}
