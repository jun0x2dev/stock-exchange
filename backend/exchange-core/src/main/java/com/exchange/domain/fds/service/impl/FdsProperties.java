package com.exchange.domain.fds.service.impl;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 이상거래 탐지 기준값(exchange.fds). 모두 프로젝트 정책이며 거래소 규정이 아니다. */
@ConfigurationProperties("exchange.fds")
public record FdsProperties(Spoofing spoofing, Matched matched, Login login) {

	/** 허수성 호가. */
	public record Spoofing(int lookbackMinutes, int maxLifetimeSeconds, int maxFillPercent, int fakeToReal,
			int minDepthSharePercent) {
	}

	/** 통정매매. */
	public record Matched(int lookbackMinutes, int maxGapSeconds, int minMatches) {
	}

	/** 비정상 로그인. */
	public record Login(int lookbackMinutes, int minAccountsPerIp, int maxFailuresPerIp, int failuresBeforeSuccess) {
	}
}
