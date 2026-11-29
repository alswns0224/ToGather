package com.togather.perf;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.File;
import java.io.IOException;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 성능 시험 전용 내장 PostgreSQL. 개발 DB와 분리된 폴더·포트를 쓴다. */
@TestConfiguration(proxyBeanMethods = false)
public class PerfPostgresConfig {

    @Bean(destroyMethod = "close")
    public EmbeddedPostgres perfPostgres() throws IOException {
        return EmbeddedPostgres.builder()
                .setDataDirectory(new File(".perf-postgres"))
                .setCleanDataDirectory(false)
                .setPort(54330)
                .start();
    }

    /**
     * 실제 배포처럼 연결 풀(Hikari, 기본 10개)을 쓴다. zonky의 getPostgresDatabase()는 풀이 없어
     * 요청마다 새 연결을 열고, Windows Postgres는 연결마다 프로세스를 띄워서 결과가 크게 느려진다.
     * PERF_NO_POOL=true면 풀 없이 (개발용 bootTestRun과 같은 조건).
     */
    @Bean(destroyMethod = "")
    @Primary
    public DataSource dataSource(EmbeddedPostgres postgres) {
        if (Boolean.parseBoolean(System.getenv("PERF_NO_POOL"))) {
            return postgres.getPostgresDatabase();
        }
        HikariDataSource pool = new HikariDataSource();
        pool.setDataSource(postgres.getPostgresDatabase());
        pool.setPoolName("perf");
        return pool;
    }
}
