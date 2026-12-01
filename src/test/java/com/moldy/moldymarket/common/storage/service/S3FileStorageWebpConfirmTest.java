package com.moldy.moldymarket.common.storage.service;

import com.moldy.moldymarket.common.storage.config.S3Properties;
import com.moldy.moldymarket.common.storage.dto.request.PresignedUrlRequest;
import com.moldy.moldymarket.common.storage.dto.response.FileResponse;
import com.moldy.moldymarket.common.storage.entity.StoredFile;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.enums.FileStatus;
import com.moldy.moldymarket.common.storage.mapper.StoredFileMapper;
import com.moldy.moldymarket.common.storage.repository.StoredFileRepository;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import com.moldy.moldymarket.common.exception.AppException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class S3FileStorageWebpConfirmTest {

    @Test
    void confirmsValidWebpForProductImageAndUserAvatar() throws Exception {
        byte[] webp = encodeWebp();
        confirmWebp(webp, FilePurpose.PRODUCT_IMAGE);
        confirmWebp(webp, FilePurpose.USER_AVATAR);
    }

    @Test
    void rejectsFilenameExtensionThatDoesNotMatchDeclaredMimeType() {
        PresignedUrlRequest request = new PresignedUrlRequest();
        request.setFilename("spoofed.jpg");
        request.setContentType("image/webp");
        request.setFileSize(100L);
        request.setPurpose(FilePurpose.PRODUCT_IMAGE);
        S3FileStorageService service = new S3FileStorageService(mock(S3Client.class), mock(S3Presigner.class),
                new S3Properties(), mock(StoredFileRepository.class), mock(StoredFileMapper.class),
                mock(FileAuthorizationService.class), new FileContentValidator(), mock(StoredFileStateService.class));

        assertThatThrownBy(() -> service.createUploadUrl(UUID.randomUUID(), request))
                .isInstanceOf(AppException.class);
    }

    private void confirmWebp(byte[] webp, FilePurpose purpose) {
        UUID fileId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        StoredFile file = StoredFile.builder()
                .id(fileId).ownerId(ownerId).objectKey("uploads/test.webp")
                .originalFilename("test.webp").contentType("image/webp")
                .expectedFileSize((long) webp.length).purpose(purpose).status(FileStatus.PENDING).build();
        StoredFileRepository repository = mock(StoredFileRepository.class);
        StoredFileMapper mapper = mock(StoredFileMapper.class);
        S3Client s3 = mock(S3Client.class);
        S3Properties properties = new S3Properties();
        properties.setBucketName("moldy-market-test");
        FileAuthorizationService authorization = mock(FileAuthorizationService.class);
        StoredFileStateService state = mock(StoredFileStateService.class);
        when(repository.findById(fileId)).thenReturn(Optional.of(file));
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                .contentLength((long) webp.length).contentType("image/webp").build());
        when(s3.getObject(any(GetObjectRequest.class))).thenReturn(new ResponseInputStream<>(
                GetObjectResponse.builder().build(),
                AbortableInputStream.create(new ByteArrayInputStream(webp), () -> {})));
        when(state.completeUploadVerification(fileId, ownerId, webp.length, true)).thenAnswer(invocation -> {
            file.setActualFileSize((long) webp.length);
            file.setStatus(FileStatus.AVAILABLE);
            return file;
        });
        when(mapper.toResponse(file)).thenAnswer(invocation -> new FileResponse(
                file.getId(), file.getOriginalFilename(), file.getContentType(), file.getActualFileSize(),
                file.getPurpose(), file.getStatus(), file.getUploadedAt()));

        S3FileStorageService service = new S3FileStorageService(s3, mock(S3Presigner.class), properties,
                repository, mapper, authorization, new FileContentValidator(), state);

        FileResponse response = service.confirmUpload(fileId, ownerId);

        assertThat(response.status()).isEqualTo(FileStatus.AVAILABLE);
        assertThat(response.purpose()).isEqualTo(purpose);
    }

    private byte[] encodeWebp() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xff336699);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean written = ImageIO.write(image, "webp", output);
        image.flush();
        assertThat(written).as("WebP ImageIO writer is registered").isTrue();
        return output.toByteArray();
    }
}
