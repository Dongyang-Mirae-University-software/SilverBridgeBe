package kr.silverbridge.main.domain.notification.controller;

import kr.silverbridge.main.domain.notification.dispatch.NotificationType;
import kr.silverbridge.main.domain.notification.dto.UserNotificationCategory;
import kr.silverbridge.main.domain.notification.service.UserNotificationService;
import kr.silverbridge.main.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 내 알림 목록의 {@code type} 파라미터를 실제 HTTP 바인딩으로 고정한다(2026-12-01, 2026-11-28 전체 점검 M-9).
 *
 * <p>모르는 종류 이름은 빈 목록이 아니라 400 {@code INVALID_INPUT}이어야 한다 - 빈 목록으로 답하면 FE가
 * "그 종류 알림이 없다"로 읽는다. 서비스는 부르지 않는다.</p>
 */
@ExtendWith(MockitoExtension.class)
class UserNotificationControllerHttpTest {

    private static final String GUARDIAN_ID = "GD0001";

    @Mock private UserNotificationService userNotificationService;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(GUARDIAN_ID, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new UserNotificationController(userNotificationService))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("type이 모르는 종류 이름이면 400 INVALID_INPUT이고 서비스를 부르지 않는다")
    void 잘못된_type_400() throws Exception {
        mvc().perform(get("/api/user/me/notifications").param("category", "MEDICATION").param("type", "NOT_A_TYPE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        verifyNoInteractions(userNotificationService);
    }

    @Test
    @DisplayName("올바른 묶음·종류는 그대로 서비스에 넘긴다")
    void 올바른_type_전달() throws Exception {
        mvc().perform(get("/api/user/me/notifications").param("category", "MEDICATION").param("type", "MEDICATION_MISSED"))
                .andExpect(status().isOk());
        verify(userNotificationService).getMyNotifications(eq(GUARDIAN_ID), eq(UserNotificationCategory.MEDICATION),
                eq(NotificationType.MEDICATION_MISSED), anyInt(), anyInt());
    }
}
