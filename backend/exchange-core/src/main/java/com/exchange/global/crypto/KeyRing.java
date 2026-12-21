package com.exchange.global.crypto;

import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.util.Assert;

/**
 * 버전이 붙은 키 목록. 설정 값은 {@code 버전:Base64}를 쉼표로 잇는다(예: {@code 1:abc=,2:def=}).
 *
 * <p>새 키를 추가하고 현재 버전을 올리면 새로 만드는 값부터 새 키를 쓰고, 이전 값은 그 값에 남은 버전의 키로 읽는다.
 */
public final class KeyRing {

	private final Map<Integer, byte[]> keys;
	private final int currentVersion;

	private KeyRing(Map<Integer, byte[]> keys, int currentVersion) {
		this.keys = keys;
		this.currentVersion = currentVersion;
	}

	/**
	 * 설정 값을 읽는다. 키마다 길이를 검사하고, 현재 버전의 키가 있어야 한다.
	 *
	 * @param name     오류 메시지에 쓸 환경 변수 이름. 키 값은 메시지에 넣지 않는다.
	 * @param minBytes 키의 최소 길이
	 * @param exact    true면 정확히 minBytes여야 한다
	 */
	public static KeyRing parse(String name, String value, int currentVersion, int minBytes, boolean exact) {
		Assert.hasText(value, name + "를 설정해야 한다");
		Map<Integer, byte[]> keys = new TreeMap<>();
		for (String entry : value.split(",")) {
			String[] parts = entry.trim().split(":", 2);
			Assert.isTrue(parts.length == 2 && parts[0].matches("\\d{1,4}"), name + "는 버전:Base64 형식이어야 한다");
			byte[] key = Base64.getDecoder().decode(parts[1]);
			Assert.isTrue(exact ? key.length == minBytes : key.length >= minBytes,
				name + "의 키는 " + minBytes + "바이트" + (exact ? "여야" : " 이상이어야") + " 한다");
			Assert.isNull(keys.put(Integer.valueOf(parts[0]), key), name + "에 같은 버전이 두 번 있다");
		}
		Assert.isTrue(keys.containsKey(currentVersion), name + "에 현재 버전 " + currentVersion + "의 키가 없다");
		return new KeyRing(Map.copyOf(keys), currentVersion);
	}

	/** 새로 만드는 값에 쓰는 버전. */
	public int currentVersion() {
		return currentVersion;
	}

	/** 버전의 키. 없으면 null이다. */
	public byte[] key(int version) {
		return keys.get(version);
	}

	/** 설정된 모든 버전. */
	public Set<Integer> versions() {
		return keys.keySet();
	}
}
