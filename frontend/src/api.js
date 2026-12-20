const TOKEN_KEY = 'docvault_token';
const USERNAME_KEY = 'docvault_username';

export function getStoredToken() {
  return localStorage.getItem(TOKEN_KEY);
}

export function getStoredUsername() {
  return localStorage.getItem(USERNAME_KEY);
}

export function setAuthSession(token, username) {
  localStorage.setItem(TOKEN_KEY, token);
  localStorage.setItem(USERNAME_KEY, username);
}

export function clearAuthSession() {
  localStorage.removeItem(TOKEN_KEY);
  localStorage.removeItem(USERNAME_KEY);
}

async function request(url, options = {}) {
  const token = getStoredToken();
  const headers = new Headers(options.headers || {});

  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const response = await fetch(url, {
    ...options,
    headers,
  });

  if (response.status === 401) {
    clearAuthSession();
    window.dispatchEvent(new CustomEvent('docvault:unauthorized'));
    throw new Error('Session expired. Please log in again.');
  }

  return response;
}

async function parseErrorMessage(res, fallback) {
  try {
    const data = await res.json();
    return data.error || data.message || data.detail || fallback;
  } catch {
    const text = await res.text();
    return text || fallback;
  }
}

export const api = {
  async register(username, email, password) {
    const res = await fetch('/api/auth/register', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, email, password }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Registration failed'));
    }
    return res.json();
  },

  async login(username, password) {
    const res = await fetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Invalid username or password'));
    }
    const data = await res.json();
    setAuthSession(data.jwt, username);
    return data;
  },

  logout() {
    clearAuthSession();
  },

  async getStats() {
    const res = await request('/api/documents/stats');
    if (!res.ok) throw new Error('Failed to load document statistics');
    return res.json();
  },

  async checkChecksum(checksum) {
    const params = new URLSearchParams({ checksum });
    const res = await request(`/api/documents/check-checksum?${params.toString()}`);
    if (!res.ok) return { exists: false };
    return res.json();
  },

  async listDocuments(categoryId = null, sourcePathPrefix = null) {
    const params = new URLSearchParams();
    if (categoryId) params.set('categoryId', categoryId);
    if (sourcePathPrefix) params.set('sourcePathPrefix', sourcePathPrefix);
    const qs = params.toString();
    const res = await request(`/api/documents${qs ? '?' + qs : ''}`);
    if (!res.ok) throw new Error('Failed to load documents');
    return res.json();
  },

  async getFolders() {
    const res = await request('/api/documents/folders');
    if (!res.ok) throw new Error('Failed to load folders');
    return res.json();
  },

  async getCategories() {
    const res = await request('/api/categories');
    if (!res.ok) throw new Error('Failed to load categories');
    return res.json();
  },

  async createCategory(name, color = '#6366f1') {
    const res = await request('/api/categories', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, color }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Failed to create category'));
    }
    return res.json();
  },

  async deleteCategory(id) {
    const res = await request(`/api/categories/${id}`, {
      method: 'DELETE',
    });
    if (!res.ok && res.status !== 204) {
      throw new Error(await parseErrorMessage(res, 'Failed to delete category'));
    }
    return true;
  },

  async renameDocument(documentId, title) {
    const res = await request(`/api/documents/${documentId}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Failed to rename document'));
    }
    return res.json();
  },

  async updateDocumentCategory(documentId, categoryId = null) {
    const res = await request(`/api/documents/${documentId}/category`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ categoryId }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Failed to update category'));
    }
    return res.json();
  },

  async bulkSetCategory(documentIds, categoryId = null) {
    const res = await request('/api/documents/bulk-category', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ documentIds, categoryId }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Bulk category assignment failed'));
    }
    return res.json();
  },

  async bulkDelete(documentIds) {
    const res = await request('/api/documents/bulk-delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ documentIds }),
    });
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Bulk delete failed'));
    }
    return res.json();
  },

  async getDocument(id) {
    const res = await request(`/api/documents/${id}`);
    if (!res.ok) throw new Error('Failed to fetch document details');
    return res.json();
  },

  async searchDocuments(query, categoryId = null, page = 0, size = 20) {
    const params = new URLSearchParams();
    if (query) params.set('q', query);
    if (categoryId) params.set('categoryId', categoryId);
    params.set('page', page);
    params.set('size', size);

    const res = await request(`/api/documents/search?${params.toString()}`);
    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Search request failed'));
    }
    return res.json();
  },

  async uploadDocument(file, title, checksum = null) {
    const formData = new FormData();
    formData.append('file', file);
    if (title && title.trim()) {
      formData.append('title', title.trim());
    }
    if (checksum) {
      formData.append('checksum', checksum);
    }

    const res = await request('/api/documents', {
      method: 'POST',
      body: formData,
    });

    if (!res.ok) {
      throw new Error(await parseErrorMessage(res, 'Upload failed'));
    }
    return res.json();
  },

  async fetchDocumentBlob(id) {
    const res = await request(`/api/documents/${id}/download?inline=true`);
    if (!res.ok) throw new Error('Failed to load file preview');
    const blob = await res.blob();
    return {
      blob,
      mimeType: res.headers.get('content-type') || blob.type || 'application/octet-stream',
    };
  },

  async downloadDocument(id, filename) {
    const res = await request(`/api/documents/${id}/download`);
    if (!res.ok) throw new Error('Download failed');
    const blob = await res.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename || 'document';
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.URL.revokeObjectURL(url);
  },

  async deleteDocument(id) {
    const res = await request(`/api/documents/${id}`, {
      method: 'DELETE',
    });
    if (!res.ok && res.status !== 204) {
      throw new Error(await parseErrorMessage(res, 'Failed to delete document'));
    }
    return true;
  },

  async reindexDocument(id) {
    const res = await request(`/api/documents/${id}/reindex`, {
      method: 'POST',
    });
    if (!res.ok && res.status !== 202) {
      throw new Error('Reindexing request failed');
    }
    return true;
  },

  async reindexAll(failedOnly = false) {
    const params = new URLSearchParams({ failedOnly: String(failedOnly) });
    const res = await request(`/api/documents/reindex-all?${params.toString()}`, {
      method: 'POST',
    });
    if (!res.ok && res.status !== 202) {
      throw new Error('Bulk reindexing request failed');
    }
    return res.json();
  },
};
