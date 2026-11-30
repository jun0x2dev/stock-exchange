package com.exchange.domain.fds.service.impl;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.fds.dto.FdsAlertResponse;
import com.exchange.domain.fds.entity.FdsRule;
import com.exchange.domain.fds.repository.FdsAlertRepository;
import com.exchange.domain.fds.service.FdsService;
import com.exchange.global.response.CursorPage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 이상거래 탐지 구현. 규칙마다 SQL 한 문장으로 경보를 남긴다. */
@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class FdsServiceImpl implements FdsService {

	private final FdsAlertRepository alertRepository;
	private final FdsProperties properties;

	@Override
	@Transactional
	public int detect() {
		FdsProperties.Spoofing spoofing = properties.spoofing();
		FdsProperties.Matched matched = properties.matched();
		FdsProperties.Login login = properties.login();
		int spoofs = alertRepository.detectSpoofing(spoofing.lookbackMinutes(), spoofing.maxLifetimeSeconds(),
			spoofing.maxFillPercent(), spoofing.fakeToReal(), spoofing.minDepthSharePercent());
		int pairs = alertRepository.detectMatchedTrades(matched.lookbackMinutes(), matched.maxGapSeconds(),
			matched.minMatches());
		int logins = alertRepository.detectLoginAttacks(login.lookbackMinutes(), login.minAccountsPerIp(),
			login.maxFailuresPerIp(), login.failuresBeforeSuccess());
		report(FdsRule.SPOOFING, spoofs);
		report(FdsRule.MATCHED_TRADE, pairs);
		report(FdsRule.LOGIN_ATTACK, logins);
		return spoofs + pairs + logins;
	}

	@Override
	public CursorPage<FdsAlertResponse> find(Long cursor, int size) {
		List<FdsAlertResponse> rows = alertRepository.findRows(cursor == null ? Long.MAX_VALUE : cursor, Limit.of(size + 1))
			.stream().map(row -> FdsAlertResponse.of(row.alert(), row.owner(), row.counterparty())).toList();
		return CursorPage.of(rows, size, FdsAlertResponse::alertId);
	}

	// 새 경보가 있으면 남긴다.
	private static void report(FdsRule rule, int count) {
		if (count > 0) {
			log.warn("이상거래 경보: rule={}, count={}", rule, count);
		}
	}
}
