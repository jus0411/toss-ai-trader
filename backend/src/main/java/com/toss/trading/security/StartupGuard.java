package com.toss.trading.security;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 안전하지 않은 설정이면 스프링 빈을 만들기 전에 시작을 중단합니다.
 * 빈에서 검사하면 lazy-initialization 옵션으로 건너뛸 수 있어 이 단계에서 확인합니다.
 */
public class StartupGuard implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String mode = environment.getProperty("trading.mode", "");
        if (!"mock".equalsIgnoreCase(mode.trim())) {
            throw new IllegalStateException("TRADING_MODE=" + mode
                    + " 은(는) 사용할 수 없습니다. 실전 매매는 차단되어 있으며 mock 모드만 지원합니다.");
        }
        String address = environment.getProperty("server.address", "");
        if (!isLoopback(address)) {
            throw new IllegalStateException("server.address=" + address
                    + " 은(는) 사용할 수 없습니다. 로그인 기능이 없으므로 127.0.0.1에서만 실행할 수 있습니다.");
        }
    }

    private static boolean isLoopback(String address) {
        try {
            return !address.isBlank() && InetAddress.getByName(address.trim()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
