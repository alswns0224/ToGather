package com.togather.perf;

import com.togather.auth.service.SessionManager;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 성능 시험 전용 로그인. perf 프로필에서만 등록되고, 이 PC에서 온 요청만 받는다.
 * 테스트 소스에만 있으므로 배포 jar에는 들어가지 않는다. 절대 main에 합치지 않는다.
 */
@Profile("perf")
@RestController
public class PerfSessionController {

    private final SessionManager sessionManager;

    public PerfSessionController(SessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @PostMapping("/api/perf/session")
    public ResponseEntity<Map<String, String>> login(@RequestBody Map<String, Long> body, HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!"127.0.0.1".equals(remote) && !"0:0:0:0:0:0:0:1".equals(remote)) {
            return ResponseEntity.status(403).build();
        }
        return ResponseEntity.ok(Map.of("sessionId", sessionManager.createSession(request, body.get("userId"))));
    }
}
