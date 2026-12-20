import React, { useState, useRef } from 'react';
import { Upload, X, FileText, CheckCircle2, AlertCircle, Loader2, CopyCheck } from 'lucide-react';
import { api } from '../api';
import { formatBytes } from '../utils';

async function computeFileSha256(file) {
  if (!window.crypto?.subtle) return null;
  try {
    const buffer = await file.arrayBuffer();
    const hashBuffer = await window.crypto.subtle.digest('SHA-256', buffer);
    return Array.from(new Uint8Array(hashBuffer))
      .map((b) => b.toString(16).padStart(2, '0'))
      .join('');
  } catch {
    return null;
  }
}

export function UploadModal({ isOpen, onClose, onUploadSuccess }) {
  const [items, setItems] = useState([]);
  const [singleTitle, setSingleTitle] = useState('');
  const [skipDuplicates, setSkipDuplicates] = useState(true);
  const [dragActive, setDragActive] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState(null);
  const inputRef = useRef(null);

  if (!isOpen) return null;

  function resetAndClose() {
    if (uploading) return;
    setItems([]);
    setSingleTitle('');
    setError(null);
    onClose();
  }

  function handleDrag(e) {
    e.preventDefault();
    e.stopPropagation();
    if (e.type === 'dragenter' || e.type === 'dragover') {
      setDragActive(true);
    } else if (e.type === 'dragleave') {
      setDragActive(false);
    }
  }

  function handleDrop(e) {
    e.preventDefault();
    e.stopPropagation();
    setDragActive(false);
    if (e.dataTransfer.files && e.dataTransfer.files.length > 0) {
      addFiles(Array.from(e.dataTransfer.files));
    }
  }

  async function addFiles(fileList) {
    setError(null);
    const newEntries = fileList.map((file) => ({
      id: `${file.name}-${file.size}-${file.lastModified}-${Math.random().toString(36).slice(2, 7)}`,
      file,
      checksum: null,
      duplicate: false,
      checking: Boolean(window.crypto?.subtle),
      status: 'pending',
      errorMessage: null,
    }));

    setItems((prev) => {
      const merged = [...prev, ...newEntries];
      if (merged.length === 1 && !singleTitle) {
        setSingleTitle(merged[0].file.name.replace(/\.[^/.]+$/, ''));
      }
      return merged;
    });

    // Run client-side SHA-256 duplicate pre-checks in background
    for (const entry of newEntries) {
      const checksum = await computeFileSha256(entry.file);
      let isDuplicate = false;
      if (checksum) {
        try {
          const check = await api.checkChecksum(checksum);
          isDuplicate = Boolean(check?.exists);
        } catch {
          isDuplicate = false;
        }
      }
      setItems((prev) =>
        prev.map((item) =>
          item.id === entry.id
            ? { ...item, checksum, duplicate: isDuplicate, checking: false }
            : item
        )
      );
    }
  }

  function removeItem(id) {
    if (uploading) return;
    setItems((prev) => prev.filter((i) => i.id !== id));
  }

  async function handleUpload(e) {
    e.preventDefault();
    if (items.length === 0) {
      setError('Please select at least one file to upload');
      return;
    }

    setUploading(true);
    setError(null);

    let uploadedCount = 0;
    let failedCount = 0;

    for (const item of items) {
      if (item.status === 'done' || item.status === 'skipped') continue;

      if (item.duplicate && skipDuplicates) {
        setItems((prev) =>
          prev.map((i) => (i.id === item.id ? { ...i, status: 'skipped' } : i))
        );
        continue;
      }

      setItems((prev) =>
        prev.map((i) => (i.id === item.id ? { ...i, status: 'uploading', errorMessage: null } : i))
      );

      try {
        const titleToUse = items.length === 1 && singleTitle.trim() ? singleTitle.trim() : null;
        await api.uploadDocument(item.file, titleToUse, item.checksum);
        uploadedCount++;
        setItems((prev) =>
          prev.map((i) => (i.id === item.id ? { ...i, status: 'done' } : i))
        );
      } catch (err) {
        failedCount++;
        setItems((prev) =>
          prev.map((i) =>
            i.id === item.id
              ? { ...i, status: 'error', errorMessage: err.message || 'Upload failed' }
              : i
          )
        );
      }
    }

    setUploading(false);

    if (uploadedCount > 0) {
      onUploadSuccess();
    }

    if (failedCount === 0) {
      setItems([]);
      setSingleTitle('');
      onClose();
    } else {
      setError(`${failedCount} file(s) failed to upload. Review errors below and retry.`);
    }
  }

  const hasDuplicates = items.some((i) => i.duplicate);
  const uploadableCount = items.filter(
    (i) => i.status !== 'done' && i.status !== 'skipped' && !(i.duplicate && skipDuplicates)
  ).length;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-slate-950/80 backdrop-blur-md">
      <div className="w-full max-w-xl bg-slate-900 border border-slate-800 rounded-2xl shadow-2xl overflow-hidden animate-in fade-in zoom-in-95 duration-200">
        {/* Header */}
        <div className="flex items-center justify-between p-5 border-b border-slate-800">
          <div>
            <h3 className="font-bold text-white text-base">Upload Documents</h3>
            <p className="text-xs text-slate-400 mt-0.5">
              Drop one or multiple files to extract, auto-categorize, and index for search
            </p>
          </div>
          <button
            onClick={resetAndClose}
            disabled={uploading}
            className="p-1.5 text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 transition disabled:opacity-40"
          >
            <X className="w-5 h-5" />
          </button>
        </div>

        {/* Content */}
        <form onSubmit={handleUpload} className="p-6 space-y-4">
          {error && (
            <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/20 text-red-400 text-xs flex items-start gap-2">
              <AlertCircle className="w-4 h-4 shrink-0 mt-0.5" />
              <span>{error}</span>
            </div>
          )}

          {/* Drag and Drop Zone */}
          <div
            onDragEnter={handleDrag}
            onDragLeave={handleDrag}
            onDragOver={handleDrag}
            onDrop={handleDrop}
            onClick={() => !uploading && inputRef.current?.click()}
            className={`border-2 border-dashed rounded-xl p-6 text-center cursor-pointer transition flex flex-col items-center justify-center gap-2 ${
              dragActive
                ? 'border-indigo-500 bg-indigo-500/10'
                : 'border-slate-800 hover:border-slate-700 bg-slate-950/50'
            }`}
          >
            <input
              ref={inputRef}
              type="file"
              multiple
              className="hidden"
              onChange={(e) => {
                if (e.target.files && e.target.files.length > 0) {
                  addFiles(Array.from(e.target.files));
                  e.target.value = '';
                }
              }}
            />
            <div className="w-11 h-11 rounded-xl bg-slate-800 text-indigo-400 flex items-center justify-center">
              <Upload className="w-5 h-5" />
            </div>
            <p className="text-sm font-medium text-slate-200">
              Click to select or drag and drop files
            </p>
            <p className="text-xs text-slate-400">
              PDF, DOCX, XLSX, PPTX, TXT, HTML, RTF up to 50MB per file
            </p>
          </div>

          {/* Selected Files Queue */}
          {items.length > 0 && (
            <div className="space-y-2 max-h-56 overflow-y-auto pr-1">
              {items.map((item) => (
                <div
                  key={item.id}
                  className="flex items-center gap-3 p-2.5 rounded-xl bg-slate-950 border border-slate-800"
                >
                  <div className="w-8 h-8 rounded-lg bg-indigo-500/15 text-indigo-400 flex items-center justify-center shrink-0">
                    {item.status === 'uploading' ? (
                      <Loader2 className="w-4 h-4 animate-spin" />
                    ) : item.status === 'done' ? (
                      <CheckCircle2 className="w-4 h-4 text-emerald-400" />
                    ) : item.status === 'error' ? (
                      <AlertCircle className="w-4 h-4 text-red-400" />
                    ) : (
                      <FileText className="w-4 h-4" />
                    )}
                  </div>

                  <div className="flex-1 min-w-0">
                    <div className="flex items-center gap-2">
                      <p className="text-xs font-medium text-white truncate">{item.file.name}</p>
                      {item.duplicate && (
                        <span className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded text-[10px] font-medium bg-amber-500/15 text-amber-300 border border-amber-500/30 shrink-0">
                          <CopyCheck className="w-3 h-3" />
                          Duplicate
                        </span>
                      )}
                      {item.status === 'skipped' && (
                        <span className="text-[10px] text-slate-400 shrink-0">Skipped</span>
                      )}
                    </div>
                    <p className="text-[11px] text-slate-400">
                      {formatBytes(item.file.size)}
                      {item.checking && ' • Checking duplicates...'}
                      {item.errorMessage && (
                        <span className="text-red-400 ml-1">• {item.errorMessage}</span>
                      )}
                    </p>
                  </div>

                  {!uploading && item.status !== 'done' && (
                    <button
                      type="button"
                      onClick={() => removeItem(item.id)}
                      className="p-1 text-slate-400 hover:text-red-400 rounded transition"
                    >
                      <X className="w-4 h-4" />
                    </button>
                  )}
                </div>
              ))}
            </div>
          )}

          {/* Skip Duplicates Option */}
          {hasDuplicates && (
            <label className="flex items-center gap-2 text-xs text-slate-300 cursor-pointer select-none">
              <input
                type="checkbox"
                checked={skipDuplicates}
                onChange={(e) => setSkipDuplicates(e.target.checked)}
                disabled={uploading}
                className="rounded border-slate-700 bg-slate-950 text-indigo-600 focus:ring-indigo-500"
              />
              <span>Skip files already in vault (matched by SHA-256 checksum)</span>
            </label>
          )}

          {/* Single-file custom title input */}
          {items.length === 1 && (
            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1.5">
                Document Title <span className="text-slate-500">(optional)</span>
              </label>
              <input
                type="text"
                value={singleTitle}
                onChange={(e) => setSingleTitle(e.target.value)}
                disabled={uploading}
                placeholder="e.g. Q3 Financial Statement"
                className="w-full bg-slate-950 border border-slate-800 rounded-lg px-3 py-2 text-sm text-white placeholder-slate-500 focus:outline-none focus:border-indigo-500 focus:ring-1 focus:ring-indigo-500"
              />
            </div>
          )}

          {/* Actions */}
          <div className="flex items-center justify-end gap-3 pt-2">
            <button
              type="button"
              onClick={resetAndClose}
              disabled={uploading}
              className="px-4 py-2 text-sm text-slate-400 hover:text-white rounded-lg hover:bg-slate-800 transition disabled:opacity-40"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={uploading || items.length === 0 || (uploadableCount === 0 && !hasDuplicates)}
              className="flex items-center gap-2 px-5 py-2 rounded-lg bg-indigo-600 hover:bg-indigo-500 text-white font-medium text-sm transition shadow-lg shadow-indigo-600/25 disabled:opacity-50"
            >
              {uploading ? (
                <>
                  <Loader2 className="w-4 h-4 animate-spin" />
                  <span>Uploading...</span>
                </>
              ) : (
                <>
                  <Upload className="w-4 h-4" />
                  <span>
                    {items.length > 1
                      ? `Upload ${uploadableCount} File${uploadableCount === 1 ? '' : 's'}`
                      : 'Start Upload'}
                  </span>
                </>
              )}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
