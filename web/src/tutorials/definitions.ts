import type { ParseKeys } from "i18next";

export type TutorialIllustrationKind = "matrix" | "history" | "verdict" | "pack";

export type TutorialStep = {
  title: ParseKeys;
  body: ParseKeys;
  target?: string;
  illustration?: TutorialIllustrationKind;
};

export type FeatureTutorialKey =
  | "overview"
  | "trend"
  | "runs"
  | "runReport"
  | "packs"
  | "pack"
  | "changelog";

export const appTour = [
  {
    title: "tutorials.app.welcome.title",
    body: "tutorials.app.welcome.body",
    target: "brand",
    illustration: "verdict",
  },
  {
    title: "tutorials.app.navigation.title",
    body: "tutorials.app.navigation.body",
    target: "navigation",
  },
  {
    title: "tutorials.app.account.title",
    body: "tutorials.app.account.body",
    target: "account",
  },
] as const satisfies readonly TutorialStep[];

export const featureTutorials = {
  overview: [
    {
      title: "tutorials.features.overview.matrix.title",
      body: "tutorials.features.overview.matrix.body",
      target: "overview-matrix",
      illustration: "matrix",
    },
    {
      title: "tutorials.features.overview.cells.title",
      body: "tutorials.features.overview.cells.body",
      target: "overview-matrix",
    },
    {
      title: "tutorials.features.overview.runner.title",
      body: "tutorials.features.overview.runner.body",
      target: "runner-health",
    },
  ],
  trend: [
    {
      title: "tutorials.features.trend.history.title",
      body: "tutorials.features.trend.history.body",
      target: "trend-history",
      illustration: "history",
    },
    {
      title: "tutorials.features.trend.results.title",
      body: "tutorials.features.trend.results.body",
      target: "trend-results",
    },
    {
      title: "tutorials.features.trend.baselines.title",
      body: "tutorials.features.trend.baselines.body",
      target: "trend-baselines",
    },
  ],
  runs: [
    {
      title: "tutorials.features.runs.list.title",
      body: "tutorials.features.runs.list.body",
      target: "runs-table",
      illustration: "verdict",
    },
    {
      title: "tutorials.features.runs.open.title",
      body: "tutorials.features.runs.open.body",
      target: "runs-table",
    },
  ],
  runReport: [
    {
      title: "tutorials.features.runReport.summary.title",
      body: "tutorials.features.runReport.summary.body",
      target: "run-summary",
    },
    {
      title: "tutorials.features.runReport.results.title",
      body: "tutorials.features.runReport.results.body",
      target: "run-results",
      illustration: "verdict",
    },
    {
      title: "tutorials.features.runReport.evidence.title",
      body: "tutorials.features.runReport.evidence.body",
      target: "run-results",
    },
  ],
  packs: [
    {
      title: "tutorials.features.packs.catalog.title",
      body: "tutorials.features.packs.catalog.body",
      target: "packs-catalog",
      illustration: "pack",
    },
    {
      title: "tutorials.features.packs.lifecycle.title",
      body: "tutorials.features.packs.lifecycle.body",
      target: "packs-catalog",
    },
    {
      title: "tutorials.features.packs.adoption.title",
      body: "tutorials.features.packs.adoption.body",
      target: "packs-catalog",
    },
  ],
  pack: [
    {
      title: "tutorials.features.pack.adoption.title",
      body: "tutorials.features.pack.adoption.body",
      target: "pack-adoption",
    },
    {
      title: "tutorials.features.pack.checks.title",
      body: "tutorials.features.pack.checks.body",
      target: "pack-checks",
      illustration: "pack",
    },
    {
      title: "tutorials.features.pack.changelog.title",
      body: "tutorials.features.pack.changelog.body",
      target: "pack-changelog",
    },
  ],
  changelog: [
    {
      title: "tutorials.features.changelog.releases.title",
      body: "tutorials.features.changelog.releases.body",
      target: "release-history",
    },
    {
      title: "tutorials.features.changelog.version.title",
      body: "tutorials.features.changelog.version.body",
      target: "version",
    },
  ],
} as const satisfies Readonly<Record<FeatureTutorialKey, readonly TutorialStep[]>>;
