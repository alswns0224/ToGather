package com.togather;

import com.togather.perf.PerfPostgresConfig;
import org.springframework.boot.SpringApplication;

/**
 * 성능 시험 전용 실행 (perf/load-test 브랜치에만 둔다. main에 합치지 않는다).
 * 개발용 내장 DB(.local-postgres, 54329)와 따로 .perf-postgres(54330)를 쓰고, perf 프로필로 켠다.
 * 실행: ./gradlew bootPerfRun
 */
public class PerfTogatherApplication {

    public static void main(String[] args) {
        SpringApplication.from(TogatherApplication::main)
                .with(PerfPostgresConfig.class)
                .withAdditionalProfiles("perf")
                .run(args);
    }
}
