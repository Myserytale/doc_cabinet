package com.docvault.server.controller;

import com.docvault.server.dto.DocumentDto;
import com.docvault.server.dto.DocumentSearchResponse;
import com.docvault.server.model.Category;
import com.docvault.server.model.Document;
import com.docvault.server.model.User;
import com.docvault.server.repository.CategoryRepository;
import com.docvault.server.repository.DocumentRepository;
import com.docvault.server.repository.UserRepository;
import com.docvault.server.service.DocumentProcessingService;
import com.docvault.server.service.SearchService;
import com.docvault.server.service.StorageService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.*;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentRepository documentRepository;
    private final CategoryRepository categoryRepository;
    private final StorageService storageService;
    private final UserRepository userRepository;
    private final DocumentProcessingService documentProcessingService;
    private final SearchService searchService;

    public DocumentController(DocumentRepository documentRepository,
                              CategoryRepository categoryRepository,
                              StorageService storageService,
                              UserRepository userRepository,
                              DocumentProcessingService documentProcessingService,
                              SearchService searchService) {
        this.documentRepository = documentRepository;
        this.categoryRepository = categoryRepository;
        this.storageService = storageService;
        this.userRepository = userRepository;
        this.documentProcessingService = documentProcessingService;
        this.searchService = searchService;
    }

    private User getCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String username = ((UserDetails) auth.getPrincipal()).getUsername();
        return userRepository.findByUsername(username).orElseThrow();
    }

    public record DocumentStatsDto(
            long totalDocuments,
            long indexedDocuments,
            long processingDocuments,
            long failedDocuments,
            long totalStorageBytes
    ) {}

    @GetMapping("/stats")
    public ResponseEntity<DocumentStatsDto> getStats() {
        User user = getCurrentUser();
        List<Object[]> statusRows = documentRepository.countByStatusForUser(user.getId());

        long total = 0;
        long indexed = 0;
        long processing = 0;
        long failed = 0;

        for (Object[] row : statusRows) {
            String status = (String) row[0];
            long count = ((Number) row[1]).longValue();
            total += count;
            if ("INDEXED".equals(status)) {
                indexed += count;
            } else if ("PENDING".equals(status) || "PROCESSING".equals(status)) {
                processing += count;
            } else if ("FAILED".equals(status)) {
                failed += count;
            }
        }

        long totalBytes = documentRepository.sumSizeBytesByUserId(user.getId());
        return ResponseEntity.ok(new DocumentStatsDto(total, indexed, processing, failed, totalBytes));
    }

    @GetMapping("/check-checksum")
    public ResponseEntity<?> checkChecksum(@RequestParam("checksum") String checksum) {
        User user = getCurrentUser();
        Optional<Document> existing = documentRepository.findByUserIdAndChecksum(user.getId(), checksum);
        if (existing.isPresent()) {
            return ResponseEntity.ok(Map.of(
                    "exists", true,
                    "document", DocumentDto.from(existing.get())
            ));
        }
        return ResponseEntity.ok(Map.of("exists", false));
    }

    @PostMapping
    public ResponseEntity<?> uploadDocument(@RequestParam("file") MultipartFile file,
                                            @RequestParam(value = "title", required = false) String title,
                                            @RequestParam(value = "sourcePath", required = false) String sourcePath,
                                            @RequestParam(value = "checksum", required = false) String checksum) {
        User user = getCurrentUser();

        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body("File is empty");
        }

        try {
            String originalFilename = file.getOriginalFilename();
            String docTitle = (title != null && !title.isBlank()) ? title : originalFilename;
            String contentType = file.getContentType();
            long size = file.getSize();

            String objectName = storageService.storeFile(user.getId(), originalFilename, file.getInputStream(), contentType);

            Document document = new Document();
            document.setUser(user);
            document.setTitle(docTitle);
            document.setOriginalFilename(originalFilename);
            document.setMimeType(contentType != null ? contentType : "application/octet-stream");
            document.setSizeBytes(size);
            document.setStoragePath(objectName);
            document.setStatus("PENDING");
            if (checksum != null && !checksum.isBlank()) {
                document.setChecksum(checksum);
            }
            if (sourcePath != null && !sourcePath.isBlank()) {
                document.setSourcePath(sourcePath);
            }

            Document savedDoc = documentRepository.save(document);

            // Trigger background text extraction and Elasticsearch indexing
            documentProcessingService.processDocumentAsync(savedDoc.getId());

            return ResponseEntity.status(HttpStatus.ACCEPTED).body(DocumentDto.from(savedDoc));

        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Could not upload file: " + e.getMessage());
        }
    }

    public record FolderDto(String name, String pathPrefix, long documentCount) {}

    @GetMapping("/folders")
    public ResponseEntity<List<FolderDto>> getFolders() {
        User user = getCurrentUser();
        List<String> paths = documentRepository.findSourcePathsByUserId(user.getId());

        long webUploadsCount = documentRepository.countByUserIdAndSourcePathIsNull(user.getId());
        if (paths.isEmpty()) {
            if (webUploadsCount > 0) {
                return ResponseEntity.ok(List.of(new FolderDto("Web Uploads", "__WEB_UPLOADS__", webUploadsCount)));
            }
            return ResponseEntity.ok(List.of());
        }

        String commonPrefix = findCommonPrefix(paths);
        Map<String, FolderAccumulator> folderMap = new LinkedHashMap<>();

        for (String sp : paths) {
            String rel = (commonPrefix != null && !commonPrefix.isEmpty() && sp.startsWith(commonPrefix))
                    ? sp.substring(commonPrefix.length())
                    : sp;
            while (rel.startsWith("/")) rel = rel.substring(1);

            int slashIndex = rel.indexOf('/');
            final String topFolder;
            final String folderPrefix;
            if (slashIndex > 0) {
                topFolder = rel.substring(0, slashIndex);
                folderPrefix = (commonPrefix != null && !commonPrefix.isEmpty())
                        ? (commonPrefix.endsWith("/") ? commonPrefix + topFolder : commonPrefix + "/" + topFolder)
                        : "/" + topFolder;
            } else {
                topFolder = "Root";
                folderPrefix = (commonPrefix != null && !commonPrefix.isEmpty()) ? commonPrefix : "/";
            }

            folderMap.computeIfAbsent(topFolder, k -> new FolderAccumulator(k, folderPrefix)).increment();
        }

        List<FolderDto> result = new ArrayList<>();
        for (FolderAccumulator acc : folderMap.values()) {
            result.add(new FolderDto(acc.name, acc.pathPrefix, acc.count));
        }

        if (webUploadsCount > 0) {
            result.add(new FolderDto("Web Uploads", "__WEB_UPLOADS__", webUploadsCount));
        }

        return ResponseEntity.ok(result);
    }

    private static class FolderAccumulator {
        final String name;
        final String pathPrefix;
        long count = 0;

        FolderAccumulator(String name, String pathPrefix) {
            this.name = name;
            this.pathPrefix = pathPrefix;
        }

        void increment() { this.count++; }
    }

    private String findCommonPrefix(List<String> paths) {
        if (paths == null || paths.isEmpty()) return "";
        String prefix = paths.get(0);
        int lastSlash = prefix.lastIndexOf('/');
        if (lastSlash >= 0) {
            prefix = prefix.substring(0, lastSlash);
        }
        for (String p : paths) {
            while (!p.startsWith(prefix) && !prefix.isEmpty()) {
                int prevSlash = prefix.lastIndexOf('/');
                if (prevSlash <= 0) {
                    prefix = "";
                    break;
                }
                prefix = prefix.substring(0, prevSlash);
            }
        }
        return prefix;
    }

    @GetMapping
    public ResponseEntity<List<DocumentDto>> listDocuments(
            @RequestParam(value = "categoryId", required = false) UUID categoryId,
            @RequestParam(value = "sourcePathPrefix", required = false) String sourcePathPrefix) {
        User user = getCurrentUser();
        List<Document> docs;

        if ("__WEB_UPLOADS__".equals(sourcePathPrefix)) {
            if (categoryId != null) {
                docs = documentRepository.findByUserIdAndCategoryIdAndSourcePathIsNullOrderByCreatedAtDesc(user.getId(), categoryId);
            } else {
                docs = documentRepository.findByUserIdAndSourcePathIsNullOrderByCreatedAtDesc(user.getId());
            }
        } else if (sourcePathPrefix != null && !sourcePathPrefix.isBlank()) {
            String normalizedPrefix = sourcePathPrefix.length() > 1 && sourcePathPrefix.endsWith("/")
                    ? sourcePathPrefix.substring(0, sourcePathPrefix.length() - 1)
                    : sourcePathPrefix;
            String prefixWithSlash = normalizedPrefix.endsWith("/") ? normalizedPrefix : normalizedPrefix + "/";

            if (categoryId != null) {
                docs = documentRepository.findByUserIdAndCategoryIdAndFolderPrefixOrderByCreatedAtDesc(
                        user.getId(), categoryId, normalizedPrefix, prefixWithSlash);
            } else {
                docs = documentRepository.findByUserIdAndFolderPrefixOrderByCreatedAtDesc(
                        user.getId(), normalizedPrefix, prefixWithSlash);
            }
        } else if (categoryId != null) {
            docs = documentRepository.findByUserIdAndCategoryIdOrderByCreatedAtDesc(user.getId(), categoryId);
        } else {
            docs = documentRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
        }
        List<DocumentDto> dtos = docs.stream().map(DocumentDto::from).toList();
        return ResponseEntity.ok(dtos);
    }

    @GetMapping("/{id}")
    public ResponseEntity<DocumentDto> getDocument(@PathVariable UUID id) {
        User user = getCurrentUser();
        return documentRepository.findByIdAndUserId(id, user.getId())
                .map(doc -> ResponseEntity.ok(DocumentDto.from(doc)))
                .orElse(ResponseEntity.notFound().build());
    }

    public record PatchDocumentRequest(String title) {}

    @PatchMapping("/{id}")
    public ResponseEntity<?> patchDocument(@PathVariable UUID id, @RequestBody(required = false) PatchDocumentRequest request) {
        User user = getCurrentUser();
        Document document = documentRepository.findByIdAndUserId(id, user.getId()).orElse(null);
        if (document == null) {
            return ResponseEntity.notFound().build();
        }

        if (request == null || request.title() == null || request.title().trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Title cannot be empty"));
        }

        String trimmedTitle = request.title().trim();
        if (trimmedTitle.length() > 255) {
            return ResponseEntity.badRequest().body(Map.of("error", "Title must be at most 255 characters"));
        }

        document.setTitle(trimmedTitle);
        document.setUpdatedAt(OffsetDateTime.now());
        Document saved = documentRepository.save(document);

        Category category = saved.getCategory();
        searchService.updateDocumentMetadata(
                saved.getId().toString(),
                saved.getTitle(),
                category != null ? category.getId().toString() : null,
                category != null ? category.getName() : null
        );

        return ResponseEntity.ok(DocumentDto.from(saved));
    }

    @GetMapping("/search")
    public ResponseEntity<DocumentSearchResponse> searchDocuments(
            @RequestParam(value = "q", required = false) String query,
            @RequestParam(value = "categoryId", required = false) UUID categoryId,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        User user = getCurrentUser();
        DocumentSearchResponse results = searchService.searchDocuments(user.getId(), query, categoryId, page, size);
        return ResponseEntity.ok(results);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<?> downloadDocument(
            @PathVariable UUID id,
            @RequestParam(value = "inline", defaultValue = "false") boolean inline) {
        User user = getCurrentUser();
        Document document = documentRepository.findByIdAndUserId(id, user.getId()).orElse(null);

        if (document == null) {
            return ResponseEntity.notFound().build();
        }

        try {
            Path filePath = storageService.getFilePath(document.getStoragePath());
            FileSystemResource resource = new FileSystemResource(filePath);

            String filename = document.getOriginalFilename() != null ? document.getOriginalFilename() : "document";
            boolean isSimpleAscii = filename.chars().allMatch(c -> c >= 0x20 && c <= 0x7E && c != '"' && c != '\\');
            ContentDisposition.Builder cdBuilder = inline ? ContentDisposition.inline() : ContentDisposition.attachment();
            ContentDisposition contentDisposition = isSimpleAscii
                    ? cdBuilder.filename(filename).build()
                    : cdBuilder.filename(filename, StandardCharsets.UTF_8).build();

            MediaType mediaType;
            try {
                mediaType = MediaType.parseMediaType(document.getMimeType());
            } catch (IllegalArgumentException ex) {
                mediaType = MediaType.APPLICATION_OCTET_STREAM;
            }

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition.toString())
                    .contentType(mediaType)
                    .contentLength(document.getSizeBytes())
                    .body(resource);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error downloading file: " + e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> deleteDocument(@PathVariable UUID id) {
        User user = getCurrentUser();
        Document document = documentRepository.findByIdAndUserId(id, user.getId()).orElse(null);

        if (document == null) {
            return ResponseEntity.notFound().build();
        }

        try {
            // Delete from storage
            storageService.deleteFile(document.getStoragePath());
            // Delete from Elasticsearch
            searchService.deleteDocument(document.getId().toString());
            // Delete from PostgreSQL
            documentRepository.delete(document);

            return ResponseEntity.noContent().build();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error deleting file: " + e.getMessage());
        }
    }

    public record UpdateCategoryRequest(UUID categoryId) {}

    @PutMapping("/{id}/category")
    public ResponseEntity<?> updateCategory(@PathVariable UUID id, @RequestBody(required = false) UpdateCategoryRequest request) {
        User user = getCurrentUser();
        Document document = documentRepository.findByIdAndUserId(id, user.getId()).orElse(null);
        if (document == null) {
            return ResponseEntity.notFound().build();
        }

        Category category = null;
        if (request != null && request.categoryId() != null) {
            Optional<Category> catOpt = categoryRepository.findByIdAndUserId(request.categoryId(), user.getId());
            if (catOpt.isEmpty()) {
                return ResponseEntity.badRequest().body("Category not found");
            }
            category = catOpt.get();
        }

        document.setCategory(category);
        document.setUpdatedAt(OffsetDateTime.now());
        Document saved = documentRepository.save(document);

        searchService.updateDocumentCategory(
                saved.getId().toString(),
                category != null ? category.getId().toString() : null,
                category != null ? category.getName() : null
        );

        return ResponseEntity.ok(DocumentDto.from(saved));
    }

    public record BulkCategoryRequest(List<UUID> documentIds, UUID categoryId) {}

    @PostMapping("/bulk-category")
    public ResponseEntity<?> bulkCategory(@RequestBody BulkCategoryRequest request) {
        User user = getCurrentUser();
        if (request == null || request.documentIds() == null || request.documentIds().isEmpty()) {
            return ResponseEntity.badRequest().body("documentIds cannot be empty");
        }

        Category category = null;
        if (request.categoryId() != null) {
            Optional<Category> catOpt = categoryRepository.findByIdAndUserId(request.categoryId(), user.getId());
            if (catOpt.isEmpty()) {
                return ResponseEntity.badRequest().body("Category not found");
            }
            category = catOpt.get();
        }

        int updated = 0;
        for (UUID docId : request.documentIds()) {
            Optional<Document> docOpt = documentRepository.findByIdAndUserId(docId, user.getId());
            if (docOpt.isPresent()) {
                Document doc = docOpt.get();
                doc.setCategory(category);
                doc.setUpdatedAt(OffsetDateTime.now());
                documentRepository.save(doc);
                searchService.updateDocumentCategory(
                        doc.getId().toString(),
                        category != null ? category.getId().toString() : null,
                        category != null ? category.getName() : null
                );
                updated++;
            }
        }

        return ResponseEntity.ok(Map.of("updated", updated));
    }

    public record BulkDeleteRequest(List<UUID> documentIds) {}

    @PostMapping("/bulk-delete")
    public ResponseEntity<?> bulkDelete(@RequestBody BulkDeleteRequest request) {
        User user = getCurrentUser();
        if (request == null || request.documentIds() == null || request.documentIds().isEmpty()) {
            return ResponseEntity.badRequest().body("documentIds cannot be empty");
        }

        int deleted = 0;
        for (UUID docId : request.documentIds()) {
            Optional<Document> docOpt = documentRepository.findByIdAndUserId(docId, user.getId());
            if (docOpt.isPresent()) {
                Document doc = docOpt.get();
                try {
                    storageService.deleteFile(doc.getStoragePath());
                    searchService.deleteDocument(doc.getId().toString());
                    documentRepository.delete(doc);
                    deleted++;
                } catch (Exception e) {
                    // ignore individual deletion errors to proceed with bulk
                }
            }
        }

        return ResponseEntity.ok(Map.of("deleted", deleted));
    }

    @PostMapping("/{id}/reindex")
    public ResponseEntity<?> reindexDocument(@PathVariable UUID id) {
        User user = getCurrentUser();
        Document document = documentRepository.findByIdAndUserId(id, user.getId()).orElse(null);

        if (document == null) {
            return ResponseEntity.notFound().build();
        }

        document.setStatus("PENDING");
        document.setErrorMessage(null);
        document.setUpdatedAt(OffsetDateTime.now());
        documentRepository.save(document);

        documentProcessingService.processDocumentAsync(document.getId());
        return ResponseEntity.accepted().body("Reindexing triggered for document " + id);
    }

    @PostMapping("/reindex-all")
    public ResponseEntity<?> reindexAllDocuments(
            @RequestParam(value = "failedOnly", defaultValue = "false") boolean failedOnly) {
        User user = getCurrentUser();
        List<Document> docs = failedOnly
                ? documentRepository.findByUserIdAndStatus(user.getId(), "FAILED")
                : documentRepository.findByUserId(user.getId());

        OffsetDateTime now = OffsetDateTime.now();
        for (Document doc : docs) {
            doc.setStatus("PENDING");
            doc.setErrorMessage(null);
            doc.setUpdatedAt(now);
        }
        documentRepository.saveAll(docs);

        for (Document doc : docs) {
            documentProcessingService.processDocumentAsync(doc.getId());
        }

        return ResponseEntity.accepted().body(Map.of("queued", docs.size()));
    }
}
