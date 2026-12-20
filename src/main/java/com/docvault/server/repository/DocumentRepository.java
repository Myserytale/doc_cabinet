package com.docvault.server.repository;

import com.docvault.server.model.Document;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<Document, UUID> {
    List<Document> findByUserId(UUID userId);
    List<Document> findByUserIdOrderByCreatedAtDesc(UUID userId);
    List<Document> findByUserIdAndStatus(UUID userId, String status);
    List<Document> findByStatusIn(Collection<String> statuses);
    List<Document> findByUserIdAndCategoryIdOrderByCreatedAtDesc(UUID userId, UUID categoryId);
    List<Document> findByUserIdAndSourcePathStartingWithOrderByCreatedAtDesc(UUID userId, String sourcePathPrefix);
    List<Document> findByUserIdAndCategoryIdAndSourcePathStartingWithOrderByCreatedAtDesc(UUID userId, UUID categoryId, String sourcePathPrefix);
    List<Document> findByUserIdAndSourcePathIsNullOrderByCreatedAtDesc(UUID userId);
    List<Document> findByUserIdAndCategoryIdAndSourcePathIsNullOrderByCreatedAtDesc(UUID userId, UUID categoryId);
    Optional<Document> findByIdAndUserId(UUID id, UUID userId);
    Optional<Document> findByUserIdAndChecksum(UUID userId, String checksum);

    @Query("SELECT d FROM Document d WHERE d.user.id = :userId AND (d.sourcePath = :prefix OR d.sourcePath LIKE CONCAT(:prefixWithSlash, '%')) ORDER BY d.createdAt DESC")
    List<Document> findByUserIdAndFolderPrefixOrderByCreatedAtDesc(
            @Param("userId") UUID userId,
            @Param("prefix") String prefix,
            @Param("prefixWithSlash") String prefixWithSlash);

    @Query("SELECT d FROM Document d WHERE d.user.id = :userId AND d.category.id = :categoryId AND (d.sourcePath = :prefix OR d.sourcePath LIKE CONCAT(:prefixWithSlash, '%')) ORDER BY d.createdAt DESC")
    List<Document> findByUserIdAndCategoryIdAndFolderPrefixOrderByCreatedAtDesc(
            @Param("userId") UUID userId,
            @Param("categoryId") UUID categoryId,
            @Param("prefix") String prefix,
            @Param("prefixWithSlash") String prefixWithSlash);

    @Query("SELECT DISTINCT d.sourcePath FROM Document d WHERE d.user.id = :userId AND d.sourcePath IS NOT NULL")
    List<String> findDistinctSourcePathsByUserId(@Param("userId") UUID userId);

    @Query("SELECT d.sourcePath FROM Document d WHERE d.user.id = :userId AND d.sourcePath IS NOT NULL AND d.sourcePath <> ''")
    List<String> findSourcePathsByUserId(@Param("userId") UUID userId);

    @Query("SELECT d.status, COUNT(d) FROM Document d WHERE d.user.id = :userId GROUP BY d.status")
    List<Object[]> countByStatusForUser(@Param("userId") UUID userId);

    @Query("SELECT COALESCE(SUM(d.sizeBytes), 0) FROM Document d WHERE d.user.id = :userId")
    long sumSizeBytesByUserId(@Param("userId") UUID userId);

    long countByUserIdAndSourcePathIsNull(UUID userId);
}
