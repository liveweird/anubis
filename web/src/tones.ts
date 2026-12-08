// The text colours of "better" and "worse" (a score or a measurement that moved, a check that errored). A fixed shade of a colour
// (`teal.8`, `red.8`) is tuned for one scheme: teal-8 is 3.95:1 on white and red-8 3.44:1 on the dark body, both short of AA. Mantine's
// `light-color` variable is the colour its own light badges use for text, shade 9 in the light scheme (5.0:1 and 5.5:1 on white) and
// shade 0 in the dark one (over 14:1 on the dark body), so each reads in both. The words and arrows carry the meaning; colour only backs it.
export const GOOD_TEXT = "var(--mantine-color-teal-light-color)";
export const BAD_TEXT = "var(--mantine-color-red-light-color)";
