import { Typography } from "@mantine/core";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import classes from "./MarkdownView.module.css";

// Read-only renderer for the long-form Markdown the app carries (the changelog's bodies): Mantine's Typography wrapper and GFM. Ported
// from Adder's "document" variant, which is the only one Anubis has (no chat messages, mentions or previews). react-markdown renders no raw
// HTML (there is no rehype-raw), so a body can never inject markup.
export default function MarkdownView({ children }: { children: string }) {
  return (
    <Typography className={classes.document}>
      <ReactMarkdown remarkPlugins={[remarkGfm]}>{children}</ReactMarkdown>
    </Typography>
  );
}
