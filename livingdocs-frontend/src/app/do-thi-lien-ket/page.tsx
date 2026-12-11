"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import mermaid from "mermaid";
import { AppShell } from "@/components/AppShell";
import { repoService, type GitHubFileItem, type RepoItem } from "@/services/repoService";
import { codeEntityService, type CodeEntityDto } from "@/services/codeEntityService";
import { documentService } from "@/services/documentService";
import type { DocumentItem } from "@/types/document";
import {
  ExternalLink,
  GitFork,
  Maximize2,
  Minimize2,
  RefreshCw,
  RotateCcw,
  ZoomIn,
  ZoomOut,
} from "lucide-react";

mermaid.initialize({
  startOnLoad: false,
  theme: "base",
  securityLevel: "loose",
  themeVariables: {
    primaryColor: "#ecfdf5",
    primaryTextColor: "#0f172a",
    primaryBorderColor: "#059669",
    lineColor: "#64748b",
    secondaryColor: "#f8fafc",
    tertiaryColor: "#f1f5f9",
    fontFamily: "Inter, Roboto, sans-serif",
  },
  flowchart: {
    curve: "basis",
    nodeSpacing: 28,
    rankSpacing: 52,
    htmlLabels: true,
  },
});

function sanitizeLabel(text: string): string {
  return text.replace(/["`<>[\]{}()|]/g, " ").replace(/\s+/g, " ").trim().slice(0, 48);
}

function extractOwnerRepo(repo: RepoItem | undefined): string | null {
  if (!repo) return null;
  if (repo.repoFullName && repo.repoFullName.includes("/")) {
    return repo.repoFullName.trim().replace(/^\/+|\/+$/g, "");
  }
  const url = repo.cloneUrl || "";
  const match = url.match(/github\.com\/([^/\s]+\/[^/\s?#]+)/i);
  return match?.[1] ? match[1].replace(/\.git$/i, "") : null;
}

function buildGitDiagramMermaid(
  repo: RepoItem,
  tree: GitHubFileItem[],
  entities: CodeEntityDto[],
  docs: DocumentItem[]
): string {
  const lines: string[] = ["flowchart LR"];
  const repoLabel = sanitizeLabel(repo.repoFullName || repo.repoName);
  lines.push(`  ROOT["${repoLabel} (${sanitizeLabel(repo.defaultBranch || "main")})"]`);
  lines.push("  style ROOT fill:#065f46,stroke:#047857,color:#ffffff,stroke-width:2px");

  // Nhóm các tệp mã nguồn theo thư mục cấp 1/2
  const blobs = tree.filter((f) => f.type === "blob" && !f.path.includes("node_modules/"));
  const folderMap = new Map<string, string[]>();
  for (const file of blobs) {
    const parts = file.path.split("/");
    const group = parts.length > 1 ? parts.slice(0, Math.min(2, parts.length - 1)).join("/") : "Root";
    const list = folderMap.get(group) ?? [];
    list.push(parts[parts.length - 1]);
    folderMap.set(group, list);
  }

  const topFolders = Array.from(folderMap.entries())
    .sort((a, b) => b[1].length - a[1].length)
    .slice(0, 6);

  if (topFolders.length === 0) {
    lines.push(`  EMPTY["Chưa có dữ liệu Git Tree — bấm Đồng bộ ở Kho lưu trữ"]`);
    lines.push("  ROOT --> EMPTY");
  } else {
    topFolders.forEach(([folder, files], idx) => {
      const modId = `MOD_${idx}`;
      const sampleFiles = files.slice(0, 4).map((f) => sanitizeLabel(f)).join("<br/>");
      const more = files.length > 4 ? `<br/>+${files.length - 4} tệp khác` : "";
      lines.push(
        `  ${modId}["<b>${sanitizeLabel(folder)}</b> (${files.length} tệp)<br/>${sampleFiles}${more}"]`
      );
      lines.push(`  style ${modId} fill:#ffffff,stroke:#cbd5e1,color:#0f172a,stroke-width:1.5px`);
      lines.push(`  ROOT --> ${modId}`);
    });
  }

  // Các lớp / thực thể AST nổi bật
  const uniqueClasses = Array.from(
    new Map(
      entities
        .filter((e) => e.entityType === "CLASS" || e.entityType === "INTERFACE" || e.entityType === "CONTROLLER")
        .map((e) => [e.className || e.signature, e])
    ).values()
  ).slice(0, 6);

  if (uniqueClasses.length > 0) {
    lines.push('  subgraph AST["Thành phần mã nguồn (AST)"]');
    lines.push("    direction TB");
    uniqueClasses.forEach((cls, i) => {
      const cid = `AST_${i}`;
      lines.push(`    ${cid}["${sanitizeLabel(cls.className || cls.signature)}"]`);
      lines.push(`    style ${cid} fill:#f0fdf4,stroke:#86efac,color:#065f46`);
    });
    lines.push("  end");
    if (topFolders.length > 0) {
      lines.push("  MOD_0 --> AST_0");
    } else {
      lines.push("  ROOT --> AST_0");
    }
  }

  // Tài liệu LivingDocs thuộc kho này
  const repoDocs = docs.filter((d) => d.repoId === repo.repositoryId).slice(0, 6);
  if (repoDocs.length > 0) {
    lines.push('  subgraph DOCS["Tài liệu LivingDocs"]');
    lines.push("    direction TB");
    repoDocs.forEach((d, i) => {
      const did = `DOC_${i}`;
      lines.push(`    ${did}["${sanitizeLabel(d.title || `Tài liệu #${d.docId}`)}"]`);
      lines.push(`    style ${did} fill:#eff6ff,stroke:#93c5fd,color:#1e3a8a`);
    });
    lines.push("  end");
    if (uniqueClasses.length > 0) {
      lines.push("  AST_0 --> DOC_0");
    } else if (topFolders.length > 0) {
      lines.push("  MOD_0 --> DOC_0");
    } else {
      lines.push("  ROOT --> DOC_0");
    }
  }

  return lines.join("\n");
}

export default function KnowledgeGraphPage() {
  const [repos, setRepos] = useState<RepoItem[]>([]);
  const [selectedRepoId, setSelectedRepoId] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [rendering, setRendering] = useState(false);
  const [svgHtml, setSvgHtml] = useState<string>("");
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [zoom, setZoom] = useState(100);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const renderCounterRef = useRef(0);

  useEffect(() => {
    let active = true;
    repoService
      .getRepositories()
      .then((data) => {
        if (!active) return;
        const list = Array.isArray(data) ? data : [];
        setRepos(list);
        if (list.length > 0) {
          setSelectedRepoId(list[0].repositoryId);
        }
      })
      .catch(() => {
        if (active) setRepos([]);
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  const selectedRepo = useMemo(
    () => repos.find((r) => r.repositoryId === selectedRepoId) ?? repos[0],
    [repos, selectedRepoId]
  );

  const ownerRepo = useMemo(() => extractOwnerRepo(selectedRepo), [selectedRepo]);
  const externalDiagramUrl = ownerRepo ? `https://gitdiagram.com/${ownerRepo}` : null;

  const loadAndRenderDiagram = useCallback(async (repo: RepoItem | undefined) => {
    if (!repo) return;
    setRendering(true);
    setErrorMsg(null);
    try {
      const [tree, entities, docs] = await Promise.all([
        repoService.getRepositoryTree(repo.repositoryId).catch(() => [] as GitHubFileItem[]),
        codeEntityService.getByRepository(repo.repositoryId).catch(() => [] as CodeEntityDto[]),
        documentService.getDocuments().catch(() => [] as DocumentItem[]),
      ]);
      const definition = buildGitDiagramMermaid(repo, tree, entities, docs);
      renderCounterRef.current += 1;
      const { svg } = await mermaid.render(`gitdiagram-${repo.repositoryId}-${renderCounterRef.current}`, definition);
      setSvgHtml(svg);
    } catch {
      setErrorMsg("Không thể dựng sơ đồ kiến trúc cho kho lưu trữ này.");
      setSvgHtml("");
    } finally {
      setRendering(false);
    }
  }, []);

  useEffect(() => {
    if (selectedRepo) {
      void loadAndRenderDiagram(selectedRepo);
    }
  }, [selectedRepo, loadAndRenderDiagram]);

  const zoomOut = () => setZoom((z) => Math.max(50, z - 15));
  const zoomIn = () => setZoom((z) => Math.min(220, z + 15));
  const resetZoom = () => setZoom(100);

  return (
    <AppShell>
      <div
        className={
          isFullscreen
            ? "fixed inset-0 z-50 flex flex-col bg-white p-4"
            : "mx-auto flex h-[calc(100vh-96px)] max-w-7xl flex-col gap-3"
        }
      >
        {/* Header */}
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h1 className="flex items-center gap-2 text-xl font-bold text-slate-900">
            <GitFork className="text-emerald-700" size={22} />
            Đồ thị liên kết
          </h1>

          <div className="flex flex-wrap items-center gap-2">
            <select
              value={selectedRepo?.repositoryId ?? ""}
              onChange={(e) => setSelectedRepoId(Number(e.target.value))}
              disabled={loading || repos.length === 0}
              className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-sm font-medium text-slate-800 focus:border-emerald-600 focus:outline-none"
            >
              {repos.length === 0 ? (
                <option value="">Chưa có kho lưu trữ</option>
              ) : (
                repos.map((r) => (
                  <option key={r.repositoryId} value={r.repositoryId}>
                    {r.repoFullName || r.repoName} ({r.defaultBranch || "main"})
                  </option>
                ))
              )}
            </select>

            {externalDiagramUrl && (
              <a
                href={externalDiagramUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-700 px-3 py-1.5 text-xs font-semibold text-white hover:bg-emerald-800"
              >
                <ExternalLink size={13} />
                Mở GitDiagram
              </a>
            )}
          </div>
        </div>

        {/* Zoom & View Toolbar */}
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200 bg-white px-3 py-2 shadow-2xs">
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={zoomOut}
              disabled={zoom <= 50}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-100 disabled:opacity-40"
              title="Thu nhỏ"
            >
              <ZoomOut size={14} />
              Thu nhỏ
            </button>
            <span className="min-w-[48px] text-center font-mono text-xs font-bold text-slate-800">
              {zoom}%
            </span>
            <button
              type="button"
              onClick={zoomIn}
              disabled={zoom >= 220}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-100 disabled:opacity-40"
              title="Phóng to"
            >
              <ZoomIn size={14} />
              Phóng to
            </button>
            <button
              type="button"
              onClick={resetZoom}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-600 hover:bg-slate-50"
              title="Đưa về 100%"
            >
              <RotateCcw size={13} />
              100%
            </button>
          </div>

          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={() => void loadAndRenderDiagram(selectedRepo)}
              disabled={rendering || !selectedRepo}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
              title="Tải lại sơ đồ"
            >
              <RefreshCw size={13} className={rendering ? "animate-spin" : ""} />
              Tải lại
            </button>
            <button
              type="button"
              onClick={() => setIsFullscreen((v) => !v)}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-50"
              title={isFullscreen ? "Thu gọn" : "Toàn màn hình"}
            >
              {isFullscreen ? <Minimize2 size={13} /> : <Maximize2 size={13} />}
              {isFullscreen ? "Thu gọn" : "Toàn màn hình"}
            </button>
          </div>
        </div>

        {/* Diagram Canvas */}
        <div className="relative flex-1 overflow-auto rounded-xl border border-slate-200 bg-slate-50/40 p-6 shadow-sm">
          {loading || rendering ? (
            <div className="flex h-full items-center justify-center text-sm text-slate-400">
              Đang dựng sơ đồ kiến trúc từ dữ liệu kho lưu trữ...
            </div>
          ) : errorMsg ? (
            <div className="flex h-full items-center justify-center text-sm text-rose-600">
              {errorMsg}
            </div>
          ) : !svgHtml ? (
            <div className="flex h-full items-center justify-center text-sm text-slate-400">
              Chọn một kho lưu trữ để xem sơ đồ kiến trúc.
            </div>
          ) : (
            <div
              className="inline-block min-w-full origin-top-left transition-transform duration-150"
              style={{ transform: `scale(${zoom / 100})` }}
              dangerouslySetInnerHTML={{ __html: svgHtml }}
            />
          )}
        </div>
      </div>
    </AppShell>
  );
}
