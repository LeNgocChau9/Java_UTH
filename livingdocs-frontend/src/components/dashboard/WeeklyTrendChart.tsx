"use client";

import { useEffect, useId, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { Calendar, ChevronDown, ChevronLeft, ChevronRight } from "lucide-react";
import type { DashboardTrendItem } from "@/services/dashboardService";

const PAGE_SIZE = 4;
const SPRING = { type: "spring" as const, visualDuration: 0.38, bounce: 0.16 };

function colHeightPct(value: number, max: number): number {
  if (max <= 0 || value <= 0) return 0;
  return Math.max(8, Math.round((value / max) * 100));
}

function windowRangeLabel(slice: DashboardTrendItem[]): string {
  if (slice.length === 0) return "";
  if (slice.length === 1) return slice[0].period;
  const firstStart = slice[0].period.split(" - ")[0];
  const lastParts = slice[slice.length - 1].period.split(" - ");
  const lastEnd = lastParts[1] || lastParts[0];
  return `${firstStart} - ${lastEnd}`;
}

export function WeeklyTrendChart({ items }: { items: DashboardTrendItem[] }) {
  const layoutId = useId();
  const totalPages = Math.max(1, Math.ceil(items.length / PAGE_SIZE));
  const [pageFromEnd, setPageFromEnd] = useState(0);
  const [pickerOpen, setPickerOpen] = useState(false);

  useEffect(() => {
    setPageFromEnd(0);
  }, [items.length]);

  if (items.length === 0) {
    return (
      <p className="text-xs text-slate-500">
        Chưa có số liệu tuần trong cơ sở dữ liệu.
      </p>
    );
  }

  const endIdx = Math.max(PAGE_SIZE, items.length - pageFromEnd * PAGE_SIZE);
  const startIdx = Math.max(0, endIdx - PAGE_SIZE);
  const visibleItems = items.slice(startIdx, endIdx);

  const canGoOlder = startIdx > 0;
  const canGoNewer = pageFromEnd > 0;
  const rangeLabel = windowRangeLabel(visibleItems);

  const windows = Array.from({ length: totalPages }, (_, idx) => {
    const wEnd = Math.max(PAGE_SIZE, items.length - idx * PAGE_SIZE);
    const wStart = Math.max(0, wEnd - PAGE_SIZE);
    return {
      pageIndex: idx,
      label: windowRangeLabel(items.slice(wStart, wEnd)),
      isCurrent: idx === 0,
    };
  });

  const maxCount = Math.max(
    1,
    ...visibleItems.flatMap((item) => [item.createdDocs, item.approvedDocs, item.driftAlerts])
  );

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap gap-4 text-[11px] font-semibold text-slate-600">
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-[#0284c7]" /> Tài liệu tạo
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-[#059669]" /> Đã duyệt
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-[#ea580c]" /> Cảnh báo sai lệch
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-full bg-[#475569]" /> Độ bao phủ AST
          </span>
        </div>

        {/* Pin UI style calendar window control */}
        <div className="relative flex items-center gap-1.5">
          <button
            type="button"
            disabled={!canGoOlder}
            onClick={() => {
              setPageFromEnd((p) => Math.min(totalPages - 1, p + 1));
              setPickerOpen(false);
            }}
            className="grid h-8 w-8 place-items-center rounded-full bg-slate-100 text-slate-700 transition hover:bg-slate-200 disabled:opacity-35 disabled:cursor-not-allowed"
            title="Xem 4 tuần trước"
          >
            <ChevronLeft size={14} />
          </button>

          <button
            type="button"
            onClick={() => setPickerOpen((v) => !v)}
            className="inline-flex items-center gap-2 rounded-xl border border-slate-200/90 bg-white px-3 py-1.5 text-xs font-semibold text-slate-800 shadow-2xs transition hover:bg-slate-50 tabular-nums"
            title="Chọn cụm 4 tuần"
          >
            <Calendar size={13} className="text-emerald-600" />
            <span>{rangeLabel}</span>
            <ChevronDown
              size={13}
              className={`text-slate-400 transition-transform duration-200 ${pickerOpen ? "rotate-180" : ""}`}
            />
          </button>

          <button
            type="button"
            disabled={!canGoNewer}
            onClick={() => {
              setPageFromEnd((p) => Math.max(0, p - 1));
              setPickerOpen(false);
            }}
            className="grid h-8 w-8 place-items-center rounded-full bg-slate-100 text-slate-700 transition hover:bg-slate-200 disabled:opacity-35 disabled:cursor-not-allowed"
            title="Xem 4 tuần gần hơn"
          >
            <ChevronRight size={14} />
          </button>

          <AnimatePresence>
            {pickerOpen && (
              <motion.div
                initial={{ opacity: 0, y: 6, scale: 0.97 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: 4, scale: 0.97 }}
                transition={{ duration: 0.18 }}
                className="absolute right-0 top-10 z-30 w-60 rounded-2xl border border-slate-200 bg-white p-2 shadow-xl"
              >
                <div className="px-2.5 py-1.5 text-[10px] font-bold uppercase tracking-wider text-slate-400">
                  Chọn khoảng 4 tuần
                </div>
                <div className="space-y-1 max-h-72 overflow-y-auto pr-0.5">
                  {windows.map((w) => {
                    const active = w.pageIndex === pageFromEnd;
                    return (
                      <button
                        key={w.pageIndex}
                        type="button"
                        onClick={() => {
                          setPageFromEnd(w.pageIndex);
                          setPickerOpen(false);
                        }}
                        className={`relative flex w-full items-center justify-between rounded-xl px-3 py-2 text-xs font-medium tabular-nums transition ${
                          active ? "text-white" : "text-slate-700 hover:bg-slate-100"
                        }`}
                      >
                        {active && (
                          <motion.span
                            layoutId={`${layoutId}-active-window`}
                            transition={SPRING}
                            className="absolute inset-0 rounded-xl bg-emerald-600 shadow-sm"
                          />
                        )}
                        <span className="relative z-10">{w.label}</span>
                        {w.isCurrent && (
                          <span
                            className={`relative z-10 rounded-full px-1.5 py-0.5 text-[10px] font-semibold ${
                              active ? "bg-white/20 text-white" : "bg-emerald-50 text-emerald-700"
                            }`}
                          >
                            Mới nhất
                          </span>
                        )}
                      </button>
                    );
                  })}
                </div>
              </motion.div>
            )}
          </AnimatePresence>
        </div>
      </div>

      <AnimatePresence mode="wait">
        <motion.div
          key={pageFromEnd}
          initial={{ opacity: 0, y: 6 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: -6 }}
          transition={{ duration: 0.2 }}
          className="grid gap-3"
          style={{ gridTemplateColumns: `repeat(${visibleItems.length}, minmax(0, 1fr))` }}
        >
          {visibleItems.map((item) => {
            const hCreated = colHeightPct(item.createdDocs, maxCount);
            const hApproved = colHeightPct(item.approvedDocs, maxCount);
            const hDrift = colHeightPct(item.driftAlerts, maxCount);
            const isCurrentWeek = item.label === "Tuần này";

            return (
              <div
                key={`${item.period}-${item.label}`}
                className="group relative flex flex-col items-center rounded-2xl border border-slate-200/80 bg-white p-3.5 shadow-2xs transition hover:border-slate-300 hover:shadow-md"
              >
                {/* Hover tooltip */}
                <div className="pointer-events-none absolute -top-2 left-1/2 z-20 hidden -translate-x-1/2 -translate-y-full whitespace-nowrap rounded-xl bg-slate-900 px-3 py-2 text-[11px] text-white shadow-xl tabular-nums group-hover:block">
                  <div className="font-bold text-slate-200 mb-0.5">{item.period}</div>
                  <div>Tạo: {item.createdDocs} • Duyệt: {item.approvedDocs}</div>
                  <div>Cảnh báo: {item.driftAlerts} • AST: {item.coverageRate}%</div>
                </div>

                {/* Wide rectangular grouped columns with direct value labels */}
                <div className="flex h-44 w-full items-end justify-between gap-3 border-b border-slate-200 px-2 pb-1.5">
                  {[
                    { value: item.createdDocs, height: hCreated, barClass: "bg-[#0284c7]", textClass: "text-[#0369a1]" },
                    { value: item.approvedDocs, height: hApproved, barClass: "bg-[#059669]", textClass: "text-[#047857]" },
                    { value: item.driftAlerts, height: hDrift, barClass: "bg-[#ea580c]", textClass: "text-[#c2410c]" },
                  ].map((col, idx) => (
                    <div key={idx} className="flex h-full flex-1 flex-col items-center justify-end gap-1">
                      <span className={`text-[11px] font-bold tabular-nums leading-none ${col.value > 0 ? col.textClass : "text-slate-300"}`}>
                        {col.value}
                      </span>
                      <div className="flex w-full flex-1 items-end rounded-t-md bg-slate-100/80 overflow-hidden">
                        <motion.div
                          initial={{ height: 0 }}
                          animate={{ height: `${col.height}%` }}
                          transition={SPRING}
                          className={`w-full rounded-t-md ${col.barClass}`}
                        />
                      </div>
                    </div>
                  ))}
                </div>

                {/* AST Coverage pill */}
                <div className="mt-2.5 inline-flex items-center gap-1 rounded-full border border-slate-200 bg-slate-100 px-2.5 py-0.5 text-[10px] font-bold text-[#475569] tabular-nums">
                  AST {item.coverageRate}%
                </div>

                {/* Week label */}
                <div className="mt-1.5 text-center tabular-nums">
                  <p
                    className={`text-xs font-bold leading-tight ${
                      isCurrentWeek ? "text-emerald-700" : "text-slate-800"
                    }`}
                  >
                    {item.label}
                  </p>
                  {item.label !== item.period && (
                    <p className="text-[10px] text-slate-400 leading-tight mt-0.5">{item.period}</p>
                  )}
                </div>
              </div>
            );
          })}
        </motion.div>
      </AnimatePresence>
    </div>
  );
}
