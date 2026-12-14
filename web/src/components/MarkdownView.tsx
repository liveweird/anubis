import { Typography } from "@mantine/core";
import type { ReactNode } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import classes from "./MarkdownView.module.css";

// Read-only renderer for the long-form Markdown the app carries (the changelog's bodies): Mantine's Typography wrapper and GFM. Ported
// from Adder's "document" variant, which is the only one Anubis has (no chat messages, mentions or previews). react-markdown renders no raw
// HTML (there is no rehype-raw), so a body can never inject markup. `underHeading` is for a text that sits under a heading of its own,
// such as a check's "How to comply" on the pack page: the text's third-level headings (`###`) then render one level lower, as fifth-level ones.
const UNDER_HEADING = { h3: ({ children }: { children?: ReactNode }) => <h5>{children}</h5> };

export default function MarkdownView({ children, underHeading = false }: { children: string; underHeading?: boolean }) {
  return (
    <Typography className={classes.document}>
      <ReactMarkdown remarkPlugins={[remarkGfm]} components={underHeading ? UNDER_HEADING : undefined}>
        {children}
      </ReactMarkdown>
    </Typography>
  );
}
