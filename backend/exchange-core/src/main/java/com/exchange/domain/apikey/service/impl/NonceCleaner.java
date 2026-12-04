package com.exchange.domain.apikey.service.impl;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.exchange.domain.apikey.service.ApiKeyService;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 1분마다 허용 시간이 지난 nonce를 지운다. 지운 nonce로 서명한 요청은 시각 검사에서 거부된다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class NonceCleaner {

	private final ApiKeyService apiKeyService;
	private final ScheduledExecutorService worker =
		Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "nonce-cleaner"));

	/** 기동이 끝나면 시작한다. */
	@EventListener(ApplicationReadyEvent.class)
	void start() {
		worker.scheduleWithFixedDelay(this::run, 1, 1, TimeUnit.MINUTES);
	}

	/** 진행 중인 정리를 마치고 멈춘다. */
	@PreDestroy
	void stop() throws InterruptedException {
		worker.shutdown();
		worker.awaitTermination(10, TimeUnit.SECONDS);
	}

	// 실패해도 다음 주기에 다시 한다.
	private void run() {
		try {
			apiKeyService.cleanNonces();
		} catch (RuntimeException e) {
			log.error("nonce 정리 실패", e);
		}
	}
}
