package kr.silverbridge.main.domain.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "보호자 알림 종류별 수신 설정")
public record GuardianNotificationTypeSettingResponse(
        @Schema(description = "SOS 알림 - 필수, 항상 켜짐(변경 불가)") TypeSetting sos,
        @Schema(description = "이상감지(화재·흉기·낙상) 발생 알림 - 필수, 항상 켜짐(변경 불가). 푸시는 어떤 설정으로도 줄지 않는다")
        TypeSetting anomalyDetection,
        @Schema(description = "이상감지 판정 확인 요청(재촉) 알림. 끌 수 있다") TypeSetting anomalyReviewReminder,
        @Schema(description = "복약 알림. 끌 수 있다 - 내 미복용 요약과 피보호자의 \"약 드실 시간\" 알림을 함께 켜고 끈다(피보호자별 설정과 둘 다 켜져야 함, 피보호자 알림은 보호자 중 한 명이라도 켜면 나감)") TypeSetting medication,
        @Schema(description = "카메라 연결 끊김 안내 알림(AI 연결 끊김 뒤 돌아오지 않은 카메라). 끌 수 있다") TypeSetting cameraLinkLost,
        @Schema(description = "AI 기분 체크 대화의 위험 신호 알림 - 필수, 항상 켜짐(변경 불가). 푸시는 어떤 설정으로도 줄지 않는다")
        TypeSetting companionRisk,
        @Schema(description = "AI 기분 체크 주의 알림(걱정·우울이 3일 이상 이어짐, 하루 1번). 끌 수 있다") TypeSetting companionNotice) {

    @Schema(description = "종류별 설정")
    public record TypeSetting(
            @Schema(description = "수신 여부", example = "true") boolean enabled,
            @Schema(description = "true면 필수 알림이라 변경할 수 없다(FE는 잠금 표시)", example = "false") boolean required) {

        public static TypeSetting locked() {
            return new TypeSetting(true, true);
        }

        public static TypeSetting optional(boolean enabled) {
            return new TypeSetting(enabled, false);
        }
    }
}
