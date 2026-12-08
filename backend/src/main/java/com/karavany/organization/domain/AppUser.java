package com.karavany.organization.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "app_user")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "organization_id")
    private Organization organization;

    @Column(name = "full_name")
    private String fullName;

    private String login;

    @Column(name = "password_hash")
    private String passwordHash;

    private String role;

    @Column(name = "contact_channel")
    private String contactChannel;

    private boolean active = true;

    @Column(name = "must_change_password")
    private boolean mustChangePassword;

    @Column(name = "rate_caps")
    private Integer rateCaps;

    @Column(name = "last_login_at")
    private OffsetDateTime lastLoginAt;

    @Column(name = "created_at", updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected AppUser() {
    }

    public AppUser(Organization organization, String fullName, String login,
                   String passwordHash, String role, String contactChannel) {
        this.organization = organization;
        this.fullName = fullName;
        this.login = login;
        this.passwordHash = passwordHash;
        this.role = role;
        this.contactChannel = contactChannel;
    }

    public UUID getId() {
        return id;
    }

    public Organization getOrganization() {
        return organization;
    }

    public String getFullName() {
        return fullName;
    }

    public String getLogin() {
        return login;
    }

    public String getRole() {
        return role;
    }

    public String getContactChannel() {
        return contactChannel;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public OffsetDateTime getLastLoginAt() {
        return lastLoginAt;
    }

    /** UC-28: деактивация учётной записи — вход становится невозможен (FR-30). */
    public void deactivate() {
        this.active = false;
    }

    /** UC-28: восстановление доступа. */
    public void activate() {
        this.active = true;
    }

    public Integer getRateCaps() {
        return rateCaps;
    }

    /** UC-27: смена роли. */
    public void changeRole(Role newRole) {
        this.role = newRole.name();
    }

    /** UC-31: назначение или изменение ставки (крышек за сутки рейса). */
    public void assignRate(Integer rateCaps) {
        this.rateCaps = rateCaps;
    }

    /** UC-29: смена собственных учётных данных — пароль теперь выбран самим пользователем. */
    public void changeCredentials(String newLogin, String newPasswordHash) {
        if (newLogin != null) {
            this.login = newLogin;
        }
        if (newPasswordHash != null) {
            this.passwordHash = newPasswordHash;
            this.mustChangePassword = false;
        }
    }

    /** UC-30: сброс администратором — пользователь обязан сменить пароль при входе. */
    public void resetCredentials(String newLogin, String temporaryPasswordHash) {
        if (newLogin != null) {
            this.login = newLogin;
        }
        this.passwordHash = temporaryPasswordHash;
        this.mustChangePassword = true;
    }

    /** UC-26, UC-33: учётная запись с начальным паролем, который выдал администратор. */
    public void requirePasswordChange() {
        this.mustChangePassword = true;
    }

    /** UC-25: отметка успешного входа. */
    public void markLoggedIn() {
        this.lastLoginAt = OffsetDateTime.now();
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
