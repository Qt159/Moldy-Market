package com.moldy.moldymarket.common.storage.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.storage.config.S3Properties;
import com.moldy.moldymarket.common.storage.entity.StoredFile;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.enums.FileStatus;
import com.moldy.moldymarket.common.storage.mapper.StoredFileMapper;
import com.moldy.moldymarket.common.storage.repository.StoredFileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StoredFileLinkValidationTest {
    @Mock S3Client s3Client;
    @Mock S3Presigner presigner;
    @Mock S3Properties properties;
    @Mock StoredFileRepository repository;
    @Mock StoredFileMapper mapper;
    @Mock StoredFileStateService stateService;
    private S3FileStorageService service;
    private UUID ownerId;

    @BeforeEach
    void setUp() {
        ownerId = UUID.randomUUID();
        service = new S3FileStorageService(s3Client, presigner, properties, repository, mapper,
                new FileAuthorizationService(repository), new FileContentValidator(), stateService);
    }

    @Test
    void linksOnlyOwnedAvailableFilesWithMatchingPurpose() {
        UUID id = UUID.randomUUID();
        StoredFile file = file(id, ownerId, FilePurpose.PRODUCT_IMAGE, FileStatus.AVAILABLE);
        when(repository.findAllByIdForUpdate(List.of(id))).thenReturn(List.of(file));

        service.validateAndLinkFiles(List.of(id), ownerId, FilePurpose.PRODUCT_IMAGE);

        assertThat(file.getLinkedAt()).isNotNull();
        verify(repository).saveAll(List.of(file));
    }

    @Test
    void rejectsPendingDeletedWrongOwnerAndWrongPurposeFiles() {
        UUID id = UUID.randomUUID();
        StoredFile pending = file(id, ownerId, FilePurpose.PRODUCT_IMAGE, FileStatus.PENDING);
        when(repository.findAllByIdForUpdate(List.of(id))).thenReturn(List.of(pending));
        assertThatThrownBy(() -> service.validateAndLinkFiles(List.of(id), ownerId, FilePurpose.PRODUCT_IMAGE))
                .isInstanceOf(AppException.class);

        StoredFile deleted = file(id, ownerId, FilePurpose.PRODUCT_IMAGE, FileStatus.DELETED);
        when(repository.findAllByIdForUpdate(List.of(id))).thenReturn(List.of(deleted));
        assertThatThrownBy(() -> service.validateAndLinkFiles(List.of(id), ownerId, FilePurpose.PRODUCT_IMAGE))
                .isInstanceOf(AppException.class);

        StoredFile foreign = file(id, UUID.randomUUID(), FilePurpose.PRODUCT_IMAGE, FileStatus.AVAILABLE);
        when(repository.findAllByIdForUpdate(List.of(id))).thenReturn(List.of(foreign));
        assertThatThrownBy(() -> service.validateAndLinkFiles(List.of(id), ownerId, FilePurpose.PRODUCT_IMAGE))
                .isInstanceOf(AppException.class);

        StoredFile wrongPurpose = file(id, ownerId, FilePurpose.DISPUTE_EVIDENCE, FileStatus.AVAILABLE);
        when(repository.findAllByIdForUpdate(List.of(id))).thenReturn(List.of(wrongPurpose));
        assertThatThrownBy(() -> service.validateAndLinkFiles(List.of(id), ownerId, FilePurpose.PRODUCT_IMAGE))
                .isInstanceOf(AppException.class);
        verify(repository, never()).saveAll(anyList());
    }

    private StoredFile file(UUID id, UUID owner, FilePurpose purpose, FileStatus status) {
        return StoredFile.builder().id(id).ownerId(owner).purpose(purpose).status(status).build();
    }
}
