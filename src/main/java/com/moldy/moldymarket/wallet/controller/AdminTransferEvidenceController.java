package com.moldy.moldymarket.wallet.controller;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.wallet.dto.request.SubmitEvidenceRequest;
import com.moldy.moldymarket.wallet.dto.response.TransferEvidenceResponse;
import com.moldy.moldymarket.wallet.service.TransferEvidenceService;
import jakarta.validation.Valid;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/wallets/admin/evidence")
@PreAuthorize("hasAuthority('" + PermissionConstants.ADMIN_PORTAL_ACCESS + "')")
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AdminTransferEvidenceController {
      TransferEvidenceService evidenceService;

      @GetMapping
    public ResponseEntity<ApiResponse<TransferEvidenceResponse>> get(
          @RequestParam String referenceType, @RequestParam String referenceId){
          return ResponseEntity.ok(ApiResponse.success(evidenceService.findForAdmin(referenceType, referenceId).orElse(null)));
      }
    @PostMapping
    public ResponseEntity<ApiResponse<TransferEvidenceResponse>> submit(@Valid @RequestBody SubmitEvidenceRequest request){
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(evidenceService.submitLater(request)));
    }

}
