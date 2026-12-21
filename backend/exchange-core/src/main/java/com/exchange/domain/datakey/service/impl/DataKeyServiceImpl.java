package com.exchange.domain.datakey.service.impl;

import java.util.Arrays;
import java.util.List;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.datakey.dto.DataKeyStatus;
import com.exchange.domain.datakey.repository.DataKeyRepository;
import com.exchange.domain.datakey.service.DataKeyService;
import com.exchange.domain.totp.service.impl.TotpServiceImpl;
import com.exchange.domain.user.service.impl.ProfileServiceImpl;
import com.exchange.global.crypto.DataCipher;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 데이터 키 교체 구현. 새 키를 설정에 추가하고 현재 버전을 올리면 새 값부터 새 키를 쓰고, 이 작업이 옛 값을 옮긴다.
 *
 * <p>값마다 "읽은 암호문과 버전이 그대로일 때만" 바꾸는 조건부 UPDATE라, 도중에 사용자가 값을 바꾸거나 작업이 두 번
 * 돌아도 새 값을 옛 값으로 덮지 않는다.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class DataKeyServiceImpl implements DataKeyService {

	private final DataKeyRepository repository;
	private final DataCipher cipher;

	@Override
	public DataKeyStatus status() {
		List<DataKeyStatus.Item> items = repository.countByVersion().stream()
			.map(count -> new DataKeyStatus.Item(count.getKind(), count.getKeyVersion(), count.getRows())).toList();
		long stale = items.stream().filter(item -> item.keyVersion() != cipher.currentVersion())
			.mapToLong(DataKeyStatus.Item::rows).sum();
		return new DataKeyStatus(cipher.currentVersion(), stale, items);
	}

	@Override
	@Transactional
	public int rotate(int limit) {
		return rotate("TOTP", repository::findStaleTotp, repository::replaceTotp, TotpServiceImpl::purpose, limit)
			+ rotate("PHONE", repository::findStalePhones, repository::replacePhone, ProfileServiceImpl::purpose, limit);
	}

	@Override
	public void checkKeysPresent() {
		String missing = repository.countByVersion().stream()
			.filter(count -> !cipher.versions().contains(count.getKeyVersion()))
			.map(count -> count.getKind() + " 버전 " + count.getKeyVersion() + " " + count.getRows() + "건")
			.collect(Collectors.joining(", "));
		if (!missing.isEmpty()) {
			// 옛 키를 너무 일찍 지우면 그 값은 영영 읽을 수 없다. 기동을 막아 키를 되돌릴 기회를 준다.
			throw new IllegalStateException("EXCHANGE_DATA_KEYS에 없는 키로 암호화한 값이 남아 있다: " + missing);
		}
	}

	// 한 종류의 옛 값을 다시 암호화한다. 풀리지 않는 값(변조)은 건너뛰고 오류로 남겨, 나머지 교체는 이어 간다.
	private int rotate(String kind, Finder finder, Replacer replacer, LongFunction<String> purpose, int limit) {
		int rotated = 0;
		for (DataKeyRepository.Stored stored : finder.find(cipher.currentVersion(), limit)) {
			String aad = purpose.apply(stored.getUserId());
			byte[] plain;
			try {
				plain = cipher.decrypt(new DataCipher.Encrypted(stored.getKeyVersion(), stored.getData()), aad);
			} catch (IllegalStateException e) {
				log.error("데이터 키 교체 중 풀 수 없는 값: kind={}, userId={}", kind, stored.getUserId(), e);
				continue;
			}
			DataCipher.Encrypted next = cipher.encrypt(plain, aad);
			Arrays.fill(plain, (byte) 0);
			rotated += replacer.replace(stored.getUserId(), stored.getKeyVersion(), stored.getData(), next.data(),
				next.keyVersion());
		}
		if (rotated > 0) {
			log.info("데이터 키 교체: kind={}, rows={}, version={}", kind, rotated, cipher.currentVersion());
		}
		return rotated;
	}

	/** 한 종류의 옛 값을 찾는 방법. */
	@FunctionalInterface
	private interface Finder {

		/** 현재 버전이 아닌 값을 최대 limit개 찾는다. */
		List<DataKeyRepository.Stored> find(int currentVersion, int limit);
	}

	/** 한 종류의 값을 조건부로 바꾸는 방법. */
	@FunctionalInterface
	private interface Replacer {

		/** 읽은 암호문과 버전이 그대로일 때만 바꾸고, 바꾼 행 수를 반환한다. */
		int replace(long userId, int oldVersion, byte[] oldData, byte[] newData, int newVersion);
	}
}
