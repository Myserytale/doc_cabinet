package com.docvault.server.service;

import com.docvault.server.dto.IndexedDocument;
import com.docvault.server.model.Category;
import com.docvault.server.model.Document;
import com.docvault.server.repository.DocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

@Service
public class DocumentProcessingService {

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingService.class);

    private final DocumentRepository documentRepository;
    private final StorageService storageService;
    private final TextExtractionService textExtractionService;
    private final SearchService searchService;
    private final CategorizationService categorizationService;
    private final Executor documentTaskExecutor;
    private final boolean recoverOnStartup;

    public DocumentProcessingService(DocumentRepository documentRepository,
                                     StorageService storageService,
                                     TextExtractionService textExtractionService,
                                     SearchService searchService,
                                     CategorizationService categorizationService,
                                     @Qualifier("documentTaskExecutor") Executor documentTaskExecutor,
                                     @Value("${docvault.processing.recover-on-startup:true}") boolean recoverOnStartup) {
        this.documentRepository = documentRepository;
        this.storageService = storageService;
        this.textExtractionService = textExtractionService;
        this.searchService = searchService;
        this.categorizationService = categorizationService;
        this.documentTaskExecutor = documentTaskExecutor;
        this.recoverOnStartup = recoverOnStartup;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverIncompleteDocuments() {
        if (!recoverOnStartup) {
            return;
        }
        List<Document> incomplete = documentRepository.findByStatusIn(List.of("PENDING", "PROCESSING"));
        if (incomplete.isEmpty()) {
            return;
        }
        log.info("Recovering {} incomplete document(s) left in PENDING/PROCESSING state", incomplete.size());
        for (Document doc : incomplete) {
            UUID id = doc.getId();
            documentTaskExecutor.execute(() -> processDocument(id));
        }
    }

    @Async("documentTaskExecutor")
    public void processDocumentAsync(UUID documentId) {
        processDocument(documentId);
    }

    public void processDocument(UUID documentId) {
        Optional<Document> docOpt = documentRepository.findById(documentId);
        if (docOpt.isEmpty()) {
            log.warn("Document with id {} not found for processing", documentId);
            return;
        }

        Document document = docOpt.get();
        document.setStatus("PROCESSING");
        document.setUpdatedAt(OffsetDateTime.now());
        documentRepository.save(document);

        try {
            Path storedFile = storageService.getFilePath(document.getStoragePath());
            String checksum = computeSha256(storedFile);

            // Extract text directly from stored file without duplicating to /tmp
            String extractedText = textExtractionService.extractText(storedFile);

            // Auto-categorize document if not already assigned
            Category category = document.getCategory();
            if (category == null) {
                category = categorizationService.classifyAndAssign(
                        document.getUser(),
                        document.getTitle(),
                        document.getOriginalFilename(),
                        extractedText
                );
                document.setCategory(category);
            }

            // Index into Elasticsearch
            IndexedDocument indexedDoc = new IndexedDocument(
                    document.getId().toString(),
                    document.getUser().getId().toString(),
                    document.getTitle(),
                    document.getOriginalFilename(),
                    document.getMimeType(),
                    document.getSizeBytes(),
                    checksum,
                    category != null ? category.getId().toString() : null,
                    category != null ? category.getName() : null,
                    extractedText,
                    document.getCreatedAt() != null ? document.getCreatedAt().toInstant() : Instant.now()
            );
            searchService.indexDocument(indexedDoc);

            // Update document status in PostgreSQL
            document.setChecksum(checksum);
            document.setStatus("INDEXED");
            document.setErrorMessage(null);
            document.setUpdatedAt(OffsetDateTime.now());
            documentRepository.save(document);

            log.info("Document {} successfully processed, checksum calculated ({}), and indexed in Elasticsearch", documentId, checksum);
        } catch (Exception e) {
            log.error("Failed to process document {}: {}", documentId, e.getMessage(), e);
            document.setStatus("FAILED");
            document.setErrorMessage(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            document.setUpdatedAt(OffsetDateTime.now());
            documentRepository.save(document);
        }
    }

    private String computeSha256(Path filePath) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[8192];
        try (InputStream is = Files.newInputStream(filePath)) {
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
