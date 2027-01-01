#!/usr/bin/env python3
"""Small offline Tkinter interface for Folder Audit."""
from __future__ import annotations

import queue
import threading
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from folder_audit import APP_VERSION, verify, write_csv_report, write_snapshot


class FolderAuditApp:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        self.root.title(f"Folder Audit {APP_VERSION}")
        self.root.geometry("920x590")
        self.root.minsize(680, 420)
        self.results: queue.Queue[tuple[str, object]] = queue.Queue()
        self.last_report: dict[str, object] | None = None
        self.require_files = tk.BooleanVar(value=False)

        outer = ttk.Frame(root, padding=16)
        outer.pack(fill="both", expand=True)
        ttk.Label(outer, text="Проверка целостности папки", font=("", 17, "bold")).pack(anchor="w")
        ttk.Label(
            outer,
            text="Создай SHA-256 снимок и позже проверь копию. Файлы не изменяются.",
            wraplength=850,
        ).pack(anchor="w", pady=(4, 14))

        folder_row = ttk.Frame(outer)
        folder_row.pack(fill="x")
        ttk.Label(folder_row, text="Папка").pack(side="left")
        self.folder = tk.StringVar()
        ttk.Entry(folder_row, textvariable=self.folder).pack(side="left", fill="x", expand=True, padx=8)
        ttk.Button(folder_row, text="Выбрать…", command=self.choose_folder).pack(side="right")

        manifest_row = ttk.Frame(outer)
        manifest_row.pack(fill="x", pady=(8, 12))
        ttk.Label(manifest_row, text="Снимок").pack(side="left")
        self.manifest = tk.StringVar()
        ttk.Entry(manifest_row, textvariable=self.manifest).pack(side="left", fill="x", expand=True, padx=8)
        ttk.Button(manifest_row, text="Файл…", command=self.choose_manifest).pack(side="right")

        actions = ttk.Frame(outer)
        actions.pack(fill="x", pady=(0, 10))
        self.snapshot_button = ttk.Button(actions, text="Создать снимок", command=self.create_snapshot)
        self.snapshot_button.pack(side="left")
        self.verify_button = ttk.Button(actions, text="Проверить папку", command=self.verify_folder)
        self.verify_button.pack(side="left", padx=(8, 0))
        self.export_button = ttk.Button(actions, text="Экспорт CSV…", command=self.export_csv, state="disabled")
        self.export_button.pack(side="left", padx=(8, 0))
        ttk.Checkbutton(actions, text="Не создавать пустой снимок", variable=self.require_files).pack(side="left", padx=(8, 0))
        self.progress = ttk.Progressbar(actions, mode="indeterminate")
        self.progress.pack(side="left", fill="x", expand=True, padx=(14, 0))

        self.summary = tk.StringVar(value="Выбери папку и файл снимка.")
        ttk.Label(outer, textvariable=self.summary).pack(anchor="w", pady=(0, 8))

        self.table = ttk.Treeview(outer, columns=("status", "path"), show="headings", selectmode="browse")
        self.table.heading("status", text="Статус")
        self.table.heading("path", text="Относительный путь")
        self.table.column("status", width=105, stretch=False)
        self.table.column("path", width=650, stretch=True)
        scroll = ttk.Scrollbar(outer, orient="vertical", command=self.table.yview)
        self.table.configure(yscrollcommand=scroll.set)
        self.table.pack(side="left", fill="both", expand=True)
        scroll.pack(side="right", fill="y")

        ttk.Label(
            outer,
            text="Важно: храни файл снимка отдельно от проверяемой папки. Сам JSON-файл не подписан.",
            wraplength=850,
        ).pack(side="bottom", anchor="w", pady=(10, 0))
        self.root.after(100, self.poll_results)

    def choose_folder(self) -> None:
        value = filedialog.askdirectory(title="Выбери папку")
        if value:
            self.folder.set(value)

    def choose_manifest(self) -> None:
        value = filedialog.askopenfilename(
            title="Выбери файл снимка",
            filetypes=(("Снимок Folder Audit", "*.json"), ("Все файлы", "*.*")),
        )
        if value:
            self.manifest.set(value)

    def start(self, operation: str) -> None:
        if not self.folder.get().strip() or not self.manifest.get().strip():
            messagebox.showwarning("Не хватает данных", "Выбери папку и файл снимка.")
            return
        self.snapshot_button.configure(state="disabled")
        self.verify_button.configure(state="disabled")
        self.last_report = None
        self.export_button.configure(state="disabled")
        self.progress.start(10)
        self.summary.set("Обработка…")
        for item in self.table.get_children():
            self.table.delete(item)

        folder = Path(self.folder.get().strip())
        manifest = Path(self.manifest.get().strip())
        require_files = self.require_files.get()

        def worker() -> None:
            try:
                if operation == "snapshot":
                    data = write_snapshot(folder, manifest, require_files=require_files)
                    self.results.put(("snapshot", len(data["files"])))
                else:
                    self.results.put(("verify", verify(folder, manifest)))
            except Exception as error:
                self.results.put(("error", str(error)))

        threading.Thread(target=worker, daemon=True).start()

    def create_snapshot(self) -> None:
        value = filedialog.asksaveasfilename(
            title="Сохранить снимок",
            defaultextension=".json",
            initialfile="folder-audit.snapshot.json",
            filetypes=(("JSON", "*.json"), ("Все файлы", "*.*")),
        )
        if value:
            self.manifest.set(value)
            self.start("snapshot")

    def verify_folder(self) -> None:
        self.start("verify")

    def export_csv(self) -> None:
        if self.last_report is None:
            return
        value = filedialog.asksaveasfilename(
            title="Сохранить отчёт CSV",
            defaultextension=".csv",
            initialfile="folder-audit-report.csv",
            filetypes=(("CSV", "*.csv"), ("Все файлы", "*.*")),
        )
        if not value:
            return
        try:
            saved = write_csv_report(self.last_report, Path(value))
            messagebox.showinfo("Экспорт завершён", f"Отчёт сохранён: {saved}")
        except Exception as error:
            messagebox.showerror("Ошибка экспорта", str(error))

    def poll_results(self) -> None:
        try:
            kind, payload = self.results.get_nowait()
        except queue.Empty:
            self.root.after(100, self.poll_results)
            return

        self.progress.stop()
        self.snapshot_button.configure(state="normal")
        self.verify_button.configure(state="normal")
        if kind == "error":
            self.summary.set("Проверка не выполнена.")
            messagebox.showerror("Ошибка", str(payload))
        elif kind == "snapshot":
            self.last_report = None
            self.export_button.configure(state="disabled")
            self.summary.set(f"Снимок сохранён. Файлов: {payload}.")
            messagebox.showinfo("Готово", f"Снимок сохранён. Файлов: {payload}.")
        else:
            report = payload
            self.last_report = report
            self.export_button.configure(state="normal")
            counts = report["counts"]
            self.summary.set(
                f"OK: {counts['OK']}   Новые: {counts['NEW']}   "
                f"Изменённые: {counts['CHANGED']}   Отсутствуют: {counts['MISSING']}"
            )
            for row in report["files"]:
                if row["status"] != "OK":
                    self.table.insert("", "end", values=(row["status"], row["path"]))
            if report["ok"]:
                messagebox.showinfo("Проверка завершена", "Все файлы совпадают со снимком.")
            else:
                messagebox.showwarning("Найдены отличия", "Смотри список отличий в таблице.")
        self.root.after(100, self.poll_results)


def main() -> None:
    root = tk.Tk()
    FolderAuditApp(root)
    root.mainloop()


if __name__ == "__main__":
    main()
