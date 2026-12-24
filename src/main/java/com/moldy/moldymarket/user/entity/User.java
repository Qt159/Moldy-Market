package com.moldy.moldymarket.user.entity;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.wallet.entity.Wallet;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
@FieldDefaults(level = AccessLevel.PRIVATE)
@Getter
@Setter
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;

    @Column(name = "email", nullable = false, unique = true, length = 255)
    String email;

    @Column(name = "phone", length = 30)
    String phone;

    @Column(name = "password_hash", length = 255)
    String passwordHash;

    @Column(name = "google_id", unique = true, length = 255)
    String googleId;

    @Column(name = "full_name", nullable = false, length = 150)
    String fullName;

    @Setter
    @Column(name = "avatar_url", length = 1000)
    String avatarUrl;

    @Column(name = "avatar_file_id")
    UUID avatarFileId;

    @Column(name = "address", length = 500)
    String address;

    @Column(name = "trust_points", nullable = false)
    Integer trustPoints = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    UserStatus status = UserStatus.PENDING_VERIFICATION;

    @Column(name = "bank_name", length = 150)
    String bankName;

    @Column(name = "bank_account_number", length = 100)
    String bankAccountNumber;


    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    //null if account isn't blocked
    Instant lockedAt;
    String lockReason;
    UUID lockedBy;
    Instant lockedUntil;


    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();

        this.createdAt = now;
        this.updatedAt = now;

        if (this.trustPoints == null) {
            this.trustPoints = 0;
        }

        if (this.status == null) {
            this.status = UserStatus.PENDING_VERIFICATION;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }
    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public void setGoogleId(String googleId) {
        this.googleId = googleId;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public void setBankAccountNumber(String bankAccountNumber) {
        this.bankAccountNumber = bankAccountNumber;
    }

    public void setBankName(String bankName) {
        this.bankName = bankName;
    }


    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public void setTrustPoints(Integer trustPoints) {
        this.trustPoints = trustPoints;
    }

    public void setStatus(UserStatus status) {
        this.status = status;
    }

    //lock permanently
    public void lock(UUID adminId, String reason, Instant at){
        lock(adminId, reason, at, null);
    }
    public void lock(UUID adminId, String reason, Instant at, Instant until){
        if(!this.status.equals(UserStatus.ACTIVE)) throw new AppException(ErrorCode.USER_STATUS_TRANSITION_INVALID);
        this.status = UserStatus.LOCKED;
        this.lockedBy = adminId;
        this.lockReason = reason;
        this.lockedAt = at;
        this.lockedUntil = until;
    }
    public void unlock(){
        this.status = UserStatus.ACTIVE;
        this.lockReason = null;
        this.lockedBy = null;
        this.lockedAt = null;
        this.lockedUntil = null;
    }

    public boolean isLockExpired(Instant now){
        return this.status == UserStatus.LOCKED && this.lockedUntil != null && this.lockedUntil.isBefore(now);
    }

}
