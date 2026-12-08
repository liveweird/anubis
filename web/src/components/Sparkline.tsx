import "@mantine/charts/styles.layer.css";
import { Sparkline as MantineSparkline } from "@mantine/charts";
import { Box } from "@mantine/core";

const WIDTH = 120;

/**
 * A measurement's trend as a small line, oldest value first. A lazy chunk (the measurements table loads it with `lazy`): recharts
 * never enters the main bundle. The picture is only an image to a screen reader, so `label` says the values in words.
 */
export default function Sparkline({ values, label, color }: { values: number[]; label: string; color: string }) {
  return (
    <Box role="img" aria-label={label} w={WIDTH}>
      <MantineSparkline data={values} w={WIDTH} h={28} curveType="linear" color={color} fillOpacity={0} />
    </Box>
  );
}
