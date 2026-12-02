package kr.silverbridge.main.global.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 스케줄러 배선 가드(2026-12-02, #532 영향 범위 점검 L-3).
 *
 * <p>{@code TaskScheduler} 빈이 셋이다(예약 작업 {@code taskScheduler}·AI 수신 {@code aiStreamTaskScheduler}·STOMP
 * {@code messageBrokerTaskScheduler}). 이름 없이 주입하면 기동이 실패하거나 엉뚱한 풀을 받는다 - 주입 지점마다
 * {@code @Qualifier}를 적어야 한다. 예약 작업 수가 바뀌면 풀 크기({@code spring.task.scheduling.pool.size})를 다시 본다.</p>
 */
class TaskSchedulerWiringGuardTest {

    private static final Path MAIN_SOURCES = Path.of("src/main/java");

    /** 생성자·메서드 파라미터 또는 주입 필드로 TaskScheduler 를 받는 곳(같은 줄). */
    private static final Pattern INJECTION = Pattern.compile("\\bTaskScheduler\\s+\\w+\\s*[,)]");
    private static final Pattern AUTOWIRED_FIELD = Pattern.compile("@Autowired[^;]*\\bTaskScheduler\\s+\\w+\\s*;", Pattern.DOTALL);
    private static final Pattern SCHEDULED = Pattern.compile("(?m)^\\s*@(?:org\\.springframework\\.scheduling\\.annotation\\.)?Scheduled\\(");   // 정규 이름도 센다(#534 점검 L-2)

    /** 2026-12-02 기준 예약 작업 수. 늘거나 줄면 풀 크기와 application.yaml 의 목록 주석을 함께 고친다. */
    private static final int SCHEDULED_JOBS = 15;

    @Test
    @DisplayName("TaskScheduler 를 주입받는 곳은 모두 @Qualifier 로 빈 이름을 적는다")
    void injectionsAreQualified() throws IOException {
        List<String> unqualified = new ArrayList<>();
        for (Path file : javaFiles()) {
            String source = Files.readString(file);
            String[] lines = source.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                Matcher matcher = INJECTION.matcher(lines[i]);
                while (matcher.find()) {
                    String before = lines[i].substring(0, matcher.start());
                    if (!before.contains("@Qualifier(")) {
                        unqualified.add(MAIN_SOURCES.relativize(file) + ":" + (i + 1));
                    }
                }
            }
            assertThat(AUTOWIRED_FIELD.matcher(source).find())
                    .as("%s: TaskScheduler 필드 주입 대신 @Qualifier 를 단 생성자 주입을 쓴다", file).isFalse();
        }
        assertThat(unqualified).as("@Qualifier 없이 TaskScheduler 를 받는 곳").isEmpty();
    }

    @Test
    @DisplayName("예약 작업(@Scheduled)은 15종이다 - 바뀌면 스케줄러 풀 크기(3)를 다시 판단하고 이 값을 고친다")
    void scheduledJobCount() throws IOException {
        int count = 0;
        for (Path file : javaFiles()) {
            Matcher matcher = SCHEDULED.matcher(Files.readString(file));
            while (matcher.find()) {
                count++;
            }
        }
        assertThat(count).isEqualTo(SCHEDULED_JOBS);
    }

    @Test
    @DisplayName("예약 작업 수 세기는 짧은 이름과 정규 이름을 모두 센다(#534 점검 L-2)")
    void scheduledPatternCountsBothForms() {
        assertThat(SCHEDULED.matcher("    @Scheduled(fixedDelay = 1)").find()).isTrue();
        assertThat(SCHEDULED.matcher("    @org.springframework.scheduling.annotation.Scheduled(cron = \"0 0 * * * *\")").find()).isTrue();
        assertThat(SCHEDULED.matcher("    // @Scheduled 는 주석").find()).isFalse();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }
}
