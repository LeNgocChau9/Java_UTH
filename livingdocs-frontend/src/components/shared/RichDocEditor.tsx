"use client";

import { useCallback, useEffect, useRef, type ReactNode } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import {
  Bold,
  Code,
  Heading1,
  Heading2,
  Heading3,
  Italic,
  Link as LinkIcon,
  List,
  ListOrdered,
  Pilcrow,
  Quote,
  Redo2,
  Strikethrough,
  Table as TableIcon,
  Underline,
  Undo2,
} from "lucide-react";

interface RichDocEditorProps {
  value: string;
  onChange: (markdown: string) => void;
  placeholder?: string;
  minHeight?: number | string;
  rightToolbarSlot?: ReactNode;
  footerSlot?: ReactNode;
}

function markdownToVisualHtml(markdown: string): string {
  const trimmed = (markdown || "").trim();
  if (!trimmed) return "";
  try {
    return renderToStaticMarkup(
      <ReactMarkdown remarkPlugins={[remarkGfm]}>{trimmed}</ReactMarkdown>
    );
  } catch {
    return trimmed
      .split(/\n{2,}/)
      .map((p) => `<p>${p.replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/\n/g, "<br/>")}</p>`)
      .join("");
  }
}

function nodeTextClean(node: Node): string {
  return (node.textContent || "").replace(/\u00A0/g, " ");
}

function inlineToMd(node: Node): string {
  if (node.nodeType === Node.TEXT_NODE) {
    return (node.textContent || "").replace(/\u00A0/g, " ");
  }
  if (node.nodeType !== Node.ELEMENT_NODE) return "";
  const el = node as HTMLElement;
  const tag = el.tagName.toLowerCase();
  if (tag === "br") return "\n";
  const inner = Array.from(el.childNodes).map(inlineToMd).join("");
  switch (tag) {
    case "strong":
    case "b":
      return inner.trim() ? `**${inner}**` : inner;
    case "em":
    case "i":
      return inner.trim() ? `*${inner}*` : inner;
    case "s":
    case "del":
    case "strike":
      return inner.trim() ? `~~${inner}~~` : inner;
    case "code":
      return inner.includes("\n") ? `\n\`\`\`\n${inner}\n\`\`\`\n` : `\`${inner}\``;
    case "a": {
      const href = el.getAttribute("href") || "";
      return href ? `[${inner || href}](${href})` : inner;
    }
    case "img": {
      const src = el.getAttribute("src") || "";
      const alt = el.getAttribute("alt") || "image";
      return src ? `![${alt}](${src})` : "";
    }
    default:
      return inner;
  }
}

function tableElementToMd(tableEl: HTMLElement): string {
  const trs = Array.from(tableEl.querySelectorAll("tr"));
  if (trs.length === 0) return "";
  const rows: string[][] = [];
  let maxCols = 0;

  for (const tr of trs) {
    const cells = Array.from(tr.querySelectorAll("th, td")).map((cell) =>
      inlineToMd(cell)
        .replace(/\|/g, "\\|")
        .replace(/\s*\n+\s*/g, " ")
        .trim()
    );
    if (cells.length > 0) {
      maxCols = Math.max(maxCols, cells.length);
      rows.push(cells);
    }
  }
  if (rows.length === 0 || maxCols === 0) return "";

  const lines: string[] = [];
  rows.forEach((row, idx) => {
    const padded = Array.from({ length: maxCols }, (_, c) => row[c] ?? "");
    lines.push(`| ${padded.join(" | ")} |`);
    if (idx === 0) {
      lines.push(`| ${Array.from({ length: maxCols }, () => "---").join(" | ")} |`);
    }
  });
  return lines.join("\n");
}

function blockToMd(node: Node): string {
  if (node.nodeType === Node.TEXT_NODE) {
    return (node.textContent || "").replace(/\u00A0/g, " ");
  }
  if (node.nodeType !== Node.ELEMENT_NODE) return "";
  const el = node as HTMLElement;
  const tag = el.tagName.toLowerCase();

  switch (tag) {
    case "h1":
      return `# ${inlineToMd(el).trim()}\n\n`;
    case "h2":
      return `## ${inlineToMd(el).trim()}\n\n`;
    case "h3":
      return `### ${inlineToMd(el).trim()}\n\n`;
    case "h4":
    case "h5":
    case "h6":
      return `#### ${inlineToMd(el).trim()}\n\n`;
    case "pre": {
      const code = nodeTextClean(el).replace(/\n+$/, "");
      return `\`\`\`\n${code}\n\`\`\`\n\n`;
    }
    case "blockquote": {
      const lines = inlineToMd(el)
        .trim()
        .split("\n")
        .map((l) => `> ${l}`);
      return `${lines.join("\n")}\n\n`;
    }
    case "ul": {
      const items = Array.from(el.children)
        .filter((c) => c.tagName.toLowerCase() === "li")
        .map((li) => `- ${inlineToMd(li).trim()}`);
      return items.length ? `${items.join("\n")}\n\n` : "";
    }
    case "ol": {
      const items = Array.from(el.children)
        .filter((c) => c.tagName.toLowerCase() === "li")
        .map((li, i) => `${i + 1}. ${inlineToMd(li).trim()}`);
      return items.length ? `${items.join("\n")}\n\n` : "";
    }
    case "table": {
      const tbl = tableElementToMd(el);
      return tbl ? `${tbl}\n\n` : "";
    }
    case "hr":
      return `---\n\n`;
    case "p":
    case "div": {
      const hasBlockChildren = Array.from(el.children).some((c) =>
        ["p", "div", "h1", "h2", "h3", "h4", "ul", "ol", "table", "pre", "blockquote"].includes(
          c.tagName.toLowerCase()
        )
      );
      if (hasBlockChildren) {
        return Array.from(el.childNodes).map(blockToMd).join("");
      }
      const txt = inlineToMd(el).trim();
      return txt ? `${txt}\n\n` : "";
    }
    case "br":
      return "\n";
    default:
      return inlineToMd(el);
  }
}

function domToMarkdown(root: HTMLElement): string {
  const raw = Array.from(root.childNodes).map(blockToMd).join("");
  return raw.replace(/\n{3,}/g, "\n\n").trim();
}

export function RichDocEditor({
  value,
  onChange,
  placeholder = "Bắt đầu soạn thảo tài liệu trực tiếp tại đây...",
  minHeight = "100%",
  rightToolbarSlot,
  footerSlot,
}: RichDocEditorProps) {
  const editorRef = useRef<HTMLDivElement>(null);
  const lastEmittedMdRef = useRef<string | null>(null);

  useEffect(() => {
    const el = editorRef.current;
    if (!el) return;
    if (value === lastEmittedMdRef.current) {
      return;
    }
    lastEmittedMdRef.current = value;
    el.innerHTML = markdownToVisualHtml(value);
  }, [value]);

  const emitChange = useCallback(() => {
    const el = editorRef.current;
    if (!el) return;
    const md = domToMarkdown(el);
    lastEmittedMdRef.current = md;
    onChange(md);
  }, [onChange]);

  const execCmd = (command: string, cmdValue?: string) => {
    const el = editorRef.current;
    if (!el) return;
    el.focus();
    document.execCommand(command, false, cmdValue);
    emitChange();
  };

  const insertTable = () => {
    const tableHtml =
      `<table><thead><tr><th>Cột 1</th><th>Cột 2</th><th>Cột 3</th></tr></thead>` +
      `<tbody><tr><td>Nội dung 1</td><td>Nội dung 2</td><td>Nội dung 3</td></tr>` +
      `<tr><td>Dữ liệu A</td><td>Dữ liệu B</td><td>Dữ liệu C</td></tr></tbody></table><p><br/></p>`;
    execCmd("insertHTML", tableHtml);
  };

  const insertCodeBlock = () => {
    execCmd("insertHTML", `<pre><code>// Nhập đoạn mã tại đây\n</code></pre><p><br/></p>`);
  };

  const insertLink = () => {
    const url = window.prompt("Nhập đường dẫn URL:", "https://");
    if (url && url.trim()) {
      execCmd("createLink", url.trim());
    }
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", flex: 1, minHeight: 0, background: "#ffffff" }}>
      {/* Thanh công cụ soạn thảo trực quan kiểu Word / Google Docs */}
      <div
        style={{
          display: "flex",
          flexWrap: "wrap",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 8,
          padding: "7px 12px",
          borderBottom: "1px solid #e2e8f0",
          background: "#ffffff",
          flexShrink: 0,
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: 2, flexWrap: "wrap" }}>
          <button type="button" onClick={() => execCmd("formatBlock", "P")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Đoạn văn thường">
            <Pilcrow size={14} />
          </button>
          <button type="button" onClick={() => execCmd("formatBlock", "H1")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Tiêu đề lớn (H1)">
            <Heading1 size={15} />
          </button>
          <button type="button" onClick={() => execCmd("formatBlock", "H2")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Tiêu đề mục (H2)">
            <Heading2 size={15} />
          </button>
          <button type="button" onClick={() => execCmd("formatBlock", "H3")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Tiêu đề con (H3)">
            <Heading3 size={15} />
          </button>

          <div style={{ width: 1, height: 18, background: "#e2e8f0", margin: "0 4px" }} />

          <button type="button" onClick={() => execCmd("bold")} className="ld-btn ld-btn-ghost ld-btn-sm" title="In đậm (Ctrl+B)">
            <Bold size={14} />
          </button>
          <button type="button" onClick={() => execCmd("italic")} className="ld-btn ld-btn-ghost ld-btn-sm" title="In nghiêng (Ctrl+I)">
            <Italic size={14} />
          </button>
          <button type="button" onClick={() => execCmd("underline")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Gạch chân (Ctrl+U)">
            <Underline size={14} />
          </button>
          <button type="button" onClick={() => execCmd("strikeThrough")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Gạch ngang">
            <Strikethrough size={14} />
          </button>

          <div style={{ width: 1, height: 18, background: "#e2e8f0", margin: "0 4px" }} />

          <button type="button" onClick={() => execCmd("insertUnorderedList")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Danh sách dấu chấm">
            <List size={14} />
          </button>
          <button type="button" onClick={() => execCmd("insertOrderedList")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Danh sách đánh số">
            <ListOrdered size={14} />
          </button>
          <button type="button" onClick={() => execCmd("formatBlock", "BLOCKQUOTE")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Trích dẫn">
            <Quote size={14} />
          </button>
          <button type="button" onClick={insertCodeBlock} className="ld-btn ld-btn-ghost ld-btn-sm" title="Khối mã nguồn">
            <Code size={14} />
          </button>
          <button type="button" onClick={insertTable} className="ld-btn ld-btn-ghost ld-btn-sm" title="Chèn bảng biểu">
            <TableIcon size={14} />
          </button>
          <button type="button" onClick={insertLink} className="ld-btn ld-btn-ghost ld-btn-sm" title="Chèn liên kết">
            <LinkIcon size={14} />
          </button>

          <div style={{ width: 1, height: 18, background: "#e2e8f0", margin: "0 4px" }} />

          <button type="button" onClick={() => execCmd("undo")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Hoàn tác">
            <Undo2 size={14} />
          </button>
          <button type="button" onClick={() => execCmd("redo")} className="ld-btn ld-btn-ghost ld-btn-sm" title="Làm lại">
            <Redo2 size={14} />
          </button>
        </div>

        {rightToolbarSlot && (
          <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
            {rightToolbarSlot}
          </div>
        )}
      </div>

      {/* Vùng soạn thảo trực quan duy nhất (WYSIWYG) */}
      <div style={{ flex: 1, overflowY: "auto", background: "#ffffff" }}>
        <div
          ref={editorRef}
          contentEditable
          suppressContentEditableWarning
          onInput={emitChange}
          data-placeholder={placeholder}
          className="ld-rich-editor"
          style={{
            minHeight,
            padding: "24px 32px",
            outline: "none",
            fontSize: 14.5,
            lineHeight: 1.7,
            color: "#0f172a",
            maxWidth: 920,
            margin: "0 auto",
          }}
        />
      </div>

      {footerSlot}

      <style jsx global>{`
        .ld-rich-editor:empty:before {
          content: attr(data-placeholder);
          color: #94a3b8;
          pointer-events: none;
        }
        .ld-rich-editor h1 {
          font-size: 1.75rem;
          font-weight: 800;
          margin: 1rem 0 0.6rem;
          color: #0f172a;
          line-height: 1.3;
        }
        .ld-rich-editor h2 {
          font-size: 1.35rem;
          font-weight: 700;
          margin: 1rem 0 0.5rem;
          color: #0f172a;
          border-bottom: 1px solid #e2e8f0;
          padding-bottom: 0.25rem;
        }
        .ld-rich-editor h3 {
          font-size: 1.1rem;
          font-weight: 700;
          margin: 0.8rem 0 0.4rem;
          color: #1e293b;
        }
        .ld-rich-editor p {
          margin: 0.45rem 0;
        }
        .ld-rich-editor ul {
          list-style: disc;
          padding-left: 1.5rem;
          margin: 0.5rem 0;
        }
        .ld-rich-editor ol {
          list-style: decimal;
          padding-left: 1.5rem;
          margin: 0.5rem 0;
        }
        .ld-rich-editor blockquote {
          border-left: 3px solid #059669;
          background: #f0fdf4;
          padding: 0.5rem 0.9rem;
          margin: 0.6rem 0;
          color: #065f46;
          border-radius: 0 6px 6px 0;
        }
        .ld-rich-editor pre {
          background: #0f172a;
          color: #f8fafc;
          padding: 0.8rem 1rem;
          border-radius: 8px;
          font-family: Consolas, monospace;
          font-size: 13px;
          overflow-x: auto;
          margin: 0.6rem 0;
        }
        .ld-rich-editor code {
          background: #f1f5f9;
          color: #0f172a;
          padding: 0.1rem 0.35rem;
          border-radius: 4px;
          font-family: Consolas, monospace;
          font-size: 0.9em;
        }
        .ld-rich-editor pre code {
          background: transparent;
          color: inherit;
          padding: 0;
        }
        .ld-rich-editor table {
          width: 100%;
          border-collapse: collapse;
          margin: 0.85rem 0;
          font-size: 13.5px;
        }
        .ld-rich-editor th,
        .ld-rich-editor td {
          border: 1px solid #cbd5e1;
          padding: 8px 10px;
          text-align: left;
          vertical-align: top;
          min-width: 80px;
        }
        .ld-rich-editor th {
          background: #f1f5f9;
          font-weight: 700;
          color: #0f172a;
        }
        .ld-rich-editor a {
          color: #0284c7;
          text-decoration: underline;
        }
      `}</style>
    </div>
  );
}
