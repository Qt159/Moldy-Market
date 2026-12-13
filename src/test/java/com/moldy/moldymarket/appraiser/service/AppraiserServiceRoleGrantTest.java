package com.moldy.moldymarket.appraiser.service;

import com.moldy.moldymarket.adminaudit.AdminAuditService;

import com.moldy.moldymarket.appraiser.dto.response.AppraiserStatusResponse;
import com.moldy.moldymarket.appraiser.entity.Appraiser;
import com.moldy.moldymarket.appraiser.enums.AppraiserStatus;
import com.moldy.moldymarket.appraiser.helper.AppraiserHelper;
import com.moldy.moldymarket.appraiser.mapper.AppraiserMapper;
import com.moldy.moldymarket.appraiser.repository.AppraiserCategoryRepository;
import com.moldy.moldymarket.appraiser.repository.AppraiserRepository;
import com.moldy.moldymarket.category.repository.CategoryRepository;
import com.moldy.moldymarket.common.storage.repository.StoredFileRepository;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.role.repository.RoleRepository;
import com.moldy.moldymarket.security.RoleConstants;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.userrole.entity.UserRole;
import com.moldy.moldymarket.userrole.repository.UserRoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AppraiserServiceRoleGrantTest {
    @Mock private AdminAuditService audit;

    @Mock private AppraiserRepository appraiserRepository;
    @Mock private AppraiserCategoryRepository appraiserCategoryRepository;
    @Mock private CategoryRepository categoryRepository;
    @Mock private AppraiserHelper appraiserHelper;
    @Mock private AppraiserMapper appraiserMapper;
    @Mock private StoredFileRepository storedFileRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleRepository userRoleRepository;

    private AppraiserService appraiserService;

    @BeforeEach
    void setUp() {
        appraiserService = new AppraiserService(
                appraiserRepository,
                appraiserCategoryRepository,
                categoryRepository,
                appraiserHelper,
                appraiserMapper,
                storedFileRepository,
                roleRepository,
                userRoleRepository,
                audit
        );
    }

    @Test
    void approveAppraiserGrantsAppraiserRoleWhenMissing() {
        UUID userId = UUID.randomUUID();
        UUID appraiserId = UUID.randomUUID();
        Appraiser appraiser = new Appraiser(userId);
        User user = new User();
        user.setEmail("expert@moldymarket.local");
        Role appraiserRole = new Role(RoleConstants.APPRAISER);
        AppraiserStatusResponse expectedResponse = AppraiserStatusResponse.builder()
                .status(AppraiserStatus.ACTIVE)
                .build();

        when(appraiserHelper.getAppraiser(appraiserId)).thenReturn(appraiser);
        when(appraiserRepository.save(appraiser)).thenReturn(appraiser);
        when(userRoleRepository.existsByUserIdAndRole_Name(userId, RoleConstants.APPRAISER))
                .thenReturn(false);
        when(appraiserHelper.getUser(userId)).thenReturn(user);
        when(roleRepository.findByName(RoleConstants.APPRAISER)).thenReturn(Optional.of(appraiserRole));
        when(appraiserMapper.toStatusResponse(appraiser)).thenReturn(expectedResponse);

        AppraiserStatusResponse result = appraiserService.approveAppraiser(appraiserId);

        assertThat(result.getStatus()).isEqualTo(AppraiserStatus.ACTIVE);
        ArgumentCaptor<UserRole> captor = ArgumentCaptor.forClass(UserRole.class);
        verify(userRoleRepository).save(captor.capture());
        assertThat(captor.getValue().getUser()).isSameAs(user);
        assertThat(captor.getValue().getRole()).isSameAs(appraiserRole);
        assertThat(captor.getValue().getStoreId()).isNull();
    }

    @Test
    void approveAppraiserSkipsDuplicateRoleInsertWhenAlreadyGranted() {
        UUID userId = UUID.randomUUID();
        UUID appraiserId = UUID.randomUUID();
        Appraiser appraiser = new Appraiser(userId);
        AppraiserStatusResponse expectedResponse = AppraiserStatusResponse.builder()
                .status(AppraiserStatus.ACTIVE)
                .build();

        when(appraiserHelper.getAppraiser(appraiserId)).thenReturn(appraiser);
        when(appraiserRepository.save(appraiser)).thenReturn(appraiser);
        when(userRoleRepository.existsByUserIdAndRole_Name(userId, RoleConstants.APPRAISER))
                .thenReturn(true);
        when(appraiserMapper.toStatusResponse(appraiser)).thenReturn(expectedResponse);

        appraiserService.approveAppraiser(appraiserId);

        verify(userRoleRepository, never()).save(any());
        verify(roleRepository, never()).findByName(any());
    }
}
