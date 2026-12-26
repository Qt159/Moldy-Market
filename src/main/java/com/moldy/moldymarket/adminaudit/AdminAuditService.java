package com.moldy.moldymarket.adminaudit;

import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminAuditService {
    private final AdminAuditRepository entries;
    private final CurrentUser currentUser;
    private final UserRepository users;

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID actorId, AdminAuditEntry.Action action, UUID targetId, Enum<?> before, Enum<?> after) {
        entries.save(new AdminAuditEntry(actorId, action, targetId, before, after));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AdminAuditEntry.Action action, UUID targetId, Enum<?> before, Enum<?> after) {
        record(currentUser.findCurrentUser().getId(), action, targetId, before, after);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordWithdrawalAccountView(long withdrawalId, WithdrawalStatus status) {
        // The audit table uses UUID targets. Preserve the numeric ID in the low 64 bits.
        record(AdminAuditEntry.Action.WITHDRAWAL_ACCOUNT_VIEW, new UUID(0L, withdrawalId), status, status);
    }

    @Transactional(readOnly = true)
    public PagedResponse<Entry> list(AdminAuditEntry.Action action, Pageable pageable) {
        var ordered = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        var page = action == null ? entries.findAll(ordered) : entries.findByAction(action, ordered);
        var actorIds = page.stream().map(AdminAuditEntry::getActorId).distinct().toList();
        var names = users.findAllById(actorIds).stream().filter(user -> user.getFullName() != null)
                .collect(Collectors.toMap(User::getId, User::getFullName));
        return PagedResponse.of(page, page.stream()
                .map(row -> new Entry(row.getId(), row.getActorId(), names.get(row.getActorId()),
                        row.getAction(), row.getTargetId(), row.getBeforeStatus(),
                        row.getAfterStatus(), row.getCreatedAt()))
                .toList(), ordered);
    }

    public record Entry(UUID id, UUID actorId, String actorName, AdminAuditEntry.Action action,
                        UUID targetId, String beforeStatus, String afterStatus, Instant createdAt) {
        @JsonProperty("withdrawalId")
        public Long withdrawalId() {
            return action == AdminAuditEntry.Action.WITHDRAWAL_ACCOUNT_VIEW ? targetId.getLeastSignificantBits() : null;
        }
    }
}

@RestController
@RequestMapping("/api/v1/admin/audit")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN') and hasAuthority('ADMIN_PORTAL_ACCESS')")
class AdminAuditController {
    private final AdminAuditService audit;

    @GetMapping
    public ApiResponse<PagedResponse<AdminAuditService.Entry>> list(
            @RequestParam(required = false) AdminAuditEntry.Action action, Pageable pageable) {
        return ApiResponse.success(audit.list(action, pageable));
    }
}
