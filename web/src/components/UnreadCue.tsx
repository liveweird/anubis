import type { ReactNode } from "react";
import { Badge, Box } from "@mantine/core";
import classes from "./UnreadCue.module.css";

const join = (...names: (string | false | undefined)[]) => names.filter(Boolean).join(" ");

/**
 * THE unseen cue, ported from Adder's: a blue dot, or with `children` a small count badge (the changelog's "New"; `size` is `sm`, or `xs` in
 * a tight menu row). It is ALWAYS `aria-hidden`: the cue is a shape, and its words belong to the host's accessible name or description (a
 * visually hidden "(What's new)"), so a screen reader hears them once and the mark is never colour alone.
 */
export default function UnreadCue({ children, size = "sm", className }: { children?: ReactNode; size?: "xs" | "sm"; className?: string }) {
  if (children === undefined) return <span aria-hidden="true" data-unread-cue="dot" className={join(classes.dot, className)} />;
  return (
    <Badge size={size} variant="filled" color="blue" aria-hidden="true" data-unread-cue="count" className={join(classes.count, className)}>
      {children}
    </Badge>
  );
}

/**
 * Wraps what the cue flags (the account menu's button) and pins the cue to its top right corner while `show` holds. `title` is the wrapper's.
 * The ring (a body-coloured outline) separates the cue from what is underneath.
 */
export function UnreadAnchor({ show, title, children }: { show: boolean; title?: string; children: ReactNode }) {
  return (
    <Box component="span" className={classes.anchor} title={title}>
      {children}
      {show && <UnreadCue className={join(classes.corner, classes.ring)} />}
    </Box>
  );
}
