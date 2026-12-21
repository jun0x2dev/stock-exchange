package com.exchange.domain.datakey.service.impl;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.exchange.domain.datakey.service.DataKeyService;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 기동할 때 DB의 값을 읽을 키가 모두 있는지 확인하고, 1분마다 옛 키로 암호화한 값을 현재 키로 옮긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataKeyRotationWorker {

	private static final int BATCH = 200;

	private final DataKeyService dataKeyService;
	private final ScheduledExecutorService worker =
		Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "data-key-rotation"));

	/** 키가 모자라면 기동을 멈추고, 아니면 교체를 시작한다. */
	@EventListener(ApplicationReadyEvent.class)
	void start() {
		dataKeyService.checkKeysPresent();
		worker.scheduleWithFixedDelay(this::run, 1, 1, TimeUnit.MINUTES);
	}

	/** 진행 중인 교체를 마치고 멈춘다. */
	@PreDestroy
	void stop() throws InterruptedException {
		worker.shutdown();
		worker.awaitTermination(10, TimeUnit.SECONDS);
	}

	// 한 번에 옮기는 수를 제한해 트랜잭션을 짧게 유지한다. 남은 것이 있으면 바로 다음 묶음을 옮긴다. 실패해도 다음 주기에 다시 한다.
	private void run() {
		try {
			int rotated;
			do {
				rotated = dataKeyService.rotate(BATCH);
			} while (rotated > 0);
		} catch (RuntimeException e) {
			log.error("데이터 키 교체 실패", e);
		}
	}
}
