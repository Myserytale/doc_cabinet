# DocVault

Document management and full-text search platform built with Spring Boot, PostgreSQL, Apache Tika, Elasticsearch, and React.

## Architecture

- **Backend**: Java 21, Spring Boot 4.1, Spring Security (JWT), Flyway
- **Frontend**: React 19, Tailwind CSS 4, Lucide Icons, Vite 8
- **Storage**: PostgreSQL 16 (metadata), Local Filesystem Storage (binary files)
- **Text Extraction**: Apache Tika 3.4 (PDF, DOCX, XLSX, PPTX, TXT, HTML, RTF) with graceful large-file truncation
- **Search Engine**: Elasticsearch 8.13 (multi-tenant isolated querying, fuzzy matching, XSS-safe highlighting, lazy index initialization)
- **Async Processing**: Spring `ThreadPoolTaskExecutor` with backpressure, graceful shutdown, and startup recovery for interrupted jobs

## Features

- Multi-tenant JWT authentication (30-day tokens)
- Multi-file drag-and-drop uploads with SHA-256 duplicate pre-check
- Inline document preview (PDF, images, plain text) and inline title renaming
- Automatic keyword-based document categorization (`Finance`, `Legal`, `Technical`, `Academic`, `Personal`) plus custom categories
- Folder hierarchy & subfolder breadcrumb navigation for synced directories
- Bulk category assignment, bulk deletion, status filtering, sorting, and failed-job retry
- Paginated full-text search with highlighted snippets (`/` or `Ctrl+K` shortcut)

## Setup & Running

### Production (Docker Compose)

The `Dockerfile` uses a 3-stage build (Node 22 frontend build -> JDK 21 Spring Boot JAR -> JRE 21 minimal runtime), so Docker builds always serve the latest frontend and backend together.

```bash
cp .env.example .env
# Edit .env to set strong credentials and JWT_SECRET
docker compose up -d --build
```

Default port bindings:
- App UI & API: `0.0.0.0:${PORT:-8080}` -> `8080`
- PostgreSQL: `${DB_BIND_IP:-127.0.0.1}:5432` -> `5432` (loopback-only by default)
- Elasticsearch: `${ES_BIND_IP:-127.0.0.1}:9200` -> `9200` (loopback-only by default)

### Local Development

1. Start database and search services:
   ```bash
   docker compose up -d db elasticsearch
   ```
2. Run the backend:
   ```bash
   ./gradlew bootRun
   ```
   Listens on port `8080`. Files are stored in `./data/storage` by default (`DOCVAULT_STORAGE_LOCATION`).
3. Run the frontend dev server (optional, proxies `/api` to port `8080`):
   ```bash
   cd frontend
   npm install
   npm run dev
   ```
   To sync static assets for `./gradlew bootRun`:
   ```bash
   cd frontend
   npm run build
   rm -rf ../src/main/resources/static/*
   cp -r dist/* ../src/main/resources/static/
   ```

### Tests

```bash
./gradlew test
```
Unit tests run standalone; live PostgreSQL + Elasticsearch integration tests automatically run when local infrastructure is available.

## API Endpoints

All `/api/documents/**` and `/api/categories/**` endpoints require `Authorization: Bearer <token>`.

### Authentication (`/api/auth`)
- `POST /api/auth/register`: Register user (`username`, `email`, `password`)
- `POST /api/auth/login`: Authenticate and obtain JWT

### Documents (`/api/documents`)
- `POST /api/documents`: Upload file (`multipart/form-data`: `file`, optional `title`, `sourcePath`, `checksum`)
- `GET /api/documents`: List current user's documents (optional `categoryId`, `sourcePathPrefix`)
- `GET /api/documents/stats`: Vault-wide counts (`total`, `indexed`, `processing`, `failed`) and total storage bytes
- `GET /api/documents/folders`: Top-level synced folders and web-upload counts
- `GET /api/documents/check-checksum?checksum={sha256}`: Pre-flight duplicate check
- `GET /api/documents/{id}`: Retrieve document metadata and processing status
- `PATCH /api/documents/{id}`: Rename document title (syncs to Elasticsearch)
- `PUT /api/documents/{id}/category`: Assign or clear document category
- `GET /api/documents/{id}/download`: Download original file (pass `?inline=true` for inline browser preview)
- `GET /api/documents/search?q={query}&categoryId={id}&page={p}&size={s}`: Paginated full-text search with highlights
- `POST /api/documents/{id}/reindex`: Re-extract and re-index a single document
- `POST /api/documents/reindex-all?failedOnly={bool}`: Re-queue all or failed documents for processing
- `POST /api/documents/bulk-category`: Bulk assign/clear category (`documentIds`, `categoryId`)
- `POST /api/documents/bulk-delete`: Bulk delete documents (`documentIds`)
- `DELETE /api/documents/{id}`: Delete from database, storage, and search index

### Categories (`/api/categories`)
- `GET /api/categories`: List user categories with document counts
- `POST /api/categories`: Create category (`name`, `color`)
- `DELETE /api/categories/{id}`: Delete category and unassign documents

## Ingestion Pipeline

1. File is uploaded and saved to local storage (`status: PENDING`).
2. Background worker computes SHA-256 directly from stored file and extracts text via Apache Tika (`status: PROCESSING`).
3. Document is auto-categorized (if unassigned) and indexed in Elasticsearch.
4. Record is updated in PostgreSQL (`status: INDEXED` or `status: FAILED` with error details). Any jobs interrupted by a restart are automatically recovered on startup.
