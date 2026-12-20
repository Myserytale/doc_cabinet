package com.docvault.server.service;

import com.docvault.server.model.Category;
import com.docvault.server.model.User;
import com.docvault.server.repository.CategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class CategorizationServiceTest {

    private CategoryRepository categoryRepository;
    private CategorizationService categorizationService;
    private User user;

    @BeforeEach
    void setUp() {
        categoryRepository = mock(CategoryRepository.class);
        categorizationService = new CategorizationService(categoryRepository);

        user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("tester");

        when(categoryRepository.findByUserIdAndNameIgnoreCase(any(UUID.class), anyString()))
                .thenReturn(Optional.empty());
        when(categoryRepository.save(any(Category.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void shouldOverrideCvAndResumeToPersonal() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "John Doe CV 2026",
                "john_doe_cv.pdf",
                "Backend architecture, docker, kubernetes, microservices, api, database"
        );

        assertNotNull(result);
        assertEquals("Personal", result.getName());
    }

    @Test
    void shouldClassifyAcademicTitleWithBonus() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "Lecture 04 Probability",
                "lecture_04.pdf",
                "Introduction to random variable and variance."
        );

        assertNotNull(result);
        assertEquals("Academic", result.getName());
    }

    @Test
    void shouldClassifyFinanceDocument() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "Monthly Invoice",
                "invoice_2026.pdf",
                "Subtotal: 100 EUR. VAT: 19 EUR. Total due: 119 EUR. IBAN: DE001234."
        );

        assertNotNull(result);
        assertEquals("Finance", result.getName());
    }

    @Test
    void shouldClassifyLegalDocument() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "Mutual NDA",
                "mutual_nda.docx",
                "This confidentiality agreement and jurisdiction clause binds the parties."
        );

        assertNotNull(result);
        assertEquals("Legal", result.getName());
    }

    @Test
    void shouldClassifyTechnicalDocument() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "Service Architecture Spec",
                "architecture.md",
                "Kubernetes deployment, Docker container, REST API endpoint and database schema."
        );

        assertNotNull(result);
        assertEquals("Technical", result.getName());
    }

    @Test
    void shouldReturnNullForLowSignalContent() {
        Category result = categorizationService.classifyAndAssign(
                user,
                "Notes",
                "notes.txt",
                "Bought apples and coffee on Tuesday afternoon."
        );

        assertNull(result);
        verify(categoryRepository, never()).save(any());
    }
}
