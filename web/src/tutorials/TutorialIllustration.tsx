import type { ParseKeys } from "i18next";
import type { ComponentType } from "react";
import { useTranslation } from "react-i18next";
import type { TutorialIllustrationKind } from "./definitions";
import classes from "./TutorialIllustration.module.css";

function MatrixIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.matrix} aria-hidden="true">
      <span />
      <span className={classes.matrixHeading}>{t("tutorials.illustrations.matrix.pack")} A</span>
      <span className={classes.matrixHeading}>{t("tutorials.illustrations.matrix.pack")} B</span>
      <span className={classes.matrixHeading}>{t("tutorials.illustrations.matrix.repo")} A</span>
      <span className={classes.matrixCell}>82 <span>↗</span></span>
      <span className={classes.matrixCell}>74 <span>→</span></span>
      <span className={classes.matrixHeading}>{t("tutorials.illustrations.matrix.repo")} B</span>
      <span className={classes.matrixCell}>91 <span>→</span></span>
      <span className={classes.matrixCell}>68 <span>↗</span></span>
    </div>
  );
}

function HistoryIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.history} aria-hidden="true">
      <svg className={classes.historyChart} viewBox="0 0 280 90" preserveAspectRatio="none">
        <line className={classes.gridline} x1="0" y1="62" x2="280" y2="62" />
        <line className={classes.gridline} x1="0" y1="34" x2="280" y2="34" />
        <polyline points="8,72 68,60 132,67 198,38 272,18" fill="none" stroke="currentColor" strokeWidth="3" />
        <circle cx="8" cy="72" r="4" fill="currentColor" />
        <circle cx="272" cy="18" r="4" fill="currentColor" />
      </svg>
      <span className={classes.historyPoint}>
        <small>{t("tutorials.illustrations.history.older")}</small>
        <strong>{t("tutorials.illustrations.history.score")} 72</strong>
      </span>
      <span className={classes.historyPoint}>
        <small>{t("tutorials.illustrations.history.newer")}</small>
        <strong>{t("tutorials.illustrations.history.score")} 86</strong>
      </span>
    </div>
  );
}

function VerdictIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.verdict} aria-hidden="true">
      <span className={classes.verdictItem}><b className={classes.verdictMark}>✓</b>{t("tutorials.illustrations.verdict.pass")}</span>
      <span className={classes.verdictItem}><b className={classes.verdictMark}>!</b>{t("tutorials.illustrations.verdict.fail")}</span>
      <span className={classes.verdictItem}><b className={classes.verdictMark}>?</b>{t("tutorials.illustrations.verdict.error")}</span>
    </div>
  );
}

function PackIllustration() {
  const { t } = useTranslation();
  return (
    <div className={classes.pack} aria-hidden="true">
      <span className={classes.packItem}>{t("tutorials.illustrations.pack.dimension")}</span>
      <span className={classes.packItem}>{t("tutorials.illustrations.pack.checks")}</span>
      <span className={classes.packItem}>{t("tutorials.illustrations.pack.thresholds")}</span>
      <span className={classes.packItem}>{t("tutorials.illustrations.pack.guidance")}</span>
    </div>
  );
}

const ILLUSTRATIONS: Record<TutorialIllustrationKind, ComponentType> = {
  matrix: MatrixIllustration,
  history: HistoryIllustration,
  verdict: VerdictIllustration,
  pack: PackIllustration,
};

const DESCRIPTIONS: Record<TutorialIllustrationKind, ParseKeys> = {
  matrix: "tutorials.illustrations.matrix.description",
  history: "tutorials.illustrations.history.description",
  verdict: "tutorials.illustrations.verdict.description",
  pack: "tutorials.illustrations.pack.description",
};

export default function TutorialIllustration({ kind }: { kind: TutorialIllustrationKind }) {
  const { t } = useTranslation();
  const Illustration = ILLUSTRATIONS[kind];
  return (
    <figure className={classes.figure}>
      <Illustration />
      <figcaption className={classes.visuallyHidden}>{t(DESCRIPTIONS[kind])}</figcaption>
    </figure>
  );
}
