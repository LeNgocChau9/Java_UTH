"use client";

import { useEffect, useMemo, useState } from "react";
import { AppShell } from "@/components/AppShell";
import { repoService, type RepoItem } from "@/services/repoService";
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

function extractOwnerRepo(repo: RepoItem | undefined): string | null {
  if (!repo) return null;
  if (repo.repoFullName && repo.repoFullName.includes("/")) {
    return repo.repoFullName.trim().replace(/^\/+|\/+$/g, "");
  }
  const url = repo.cloneUrl || "";
  const match = url.match(/github\.com\/([^/\s]+\/[^/\s?#]+)/i);
  if (match && match[1]) {
    return match[1].replace(/\.git$/i, "");
  }
  return null;
}

export default function KnowledgeGraphPage() {
  const [repos, setRepos] = useState<RepoItem[]>([]);
  const [selectedRepoId, setSelectedRepoId] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [zoom, setZoom] = useState(100);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [reloadKey, setReloadKey] = useState(0);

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
  const diagramUrl = ownerRepo ? `https://gitdiagram.com/${ownerRepo}` : null;

  const zoomOut = () => setZoom((z) => Math.max(50, z - 15));
  const zoomIn = () => setZoom((z) => Math.min(200, z + 15));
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
              onChange={(e) => {
                setSelectedRepoId(Number(e.target.value));
                setReloadKey((k) => k + 1);
              }}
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

            {diagramUrl && (
              <a
                href={diagramUrl}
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
              disabled={zoom >= 200}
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
              onClick={() => setReloadKey((k) => k + 1)}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-50"
              title="Tải lại sơ đồ"
            >
              <RefreshCw size={13} />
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

        {/* Diagram Frame */}
        <div className="relative flex-1 overflow-auto rounded-xl border border-slate-200 bg-white shadow-sm">
          {loading ? (
            <div className="flex h-full items-center justify-center text-sm text-slate-400">
              Đang tải danh sách kho lưu trữ...
            </div>
          ) : !diagramUrl ? (
            <div className="flex h-full items-center justify-center p-6 text-center text-sm text-slate-500">
              Chưa có đường dẫn GitHub hợp lệ cho kho lưu trữ này.
            </div>
          ) : (
            <div
              style={{
                width: `${10000 / zoom}%`,
                height: `${10000 / zoom}%`,
                transform: `scale(${zoom / 100})`,
                transformOrigin: "top left",
              }}
            >
              <iframe
                key={`${diagramUrl}-${reloadKey}`}
                src={diagramUrl}
                title={`GitDiagram - ${ownerRepo}`}
                className="h-full w-full border-0"
                loading="lazy"
                referrerPolicy="no-referrer"
              />
            </div>
          )}
        </div>
      </div>
    </AppShell>
  );
}
