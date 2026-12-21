package com.exchange.domain.user.service.impl;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.user.dto.ProfileResponse;
import com.exchange.domain.user.repository.UserRepository;
import com.exchange.domain.user.service.ProfileService;
import com.exchange.global.crypto.DataCipher;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 연락처를 사용자에 묶어 암호화한다. 평문은 이 클래스 밖으로, 로그와 감사 로그에도 나가지 않는다. */
@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ProfileServiceImpl implements ProfileService {

	private final UserRepository userRepository;
	private final DataCipher cipher;
	private final AuditService auditService;

	@Override
	public ProfileResponse profile(long userId, String loginId) {
		String phone = userRepository.findPhone(userId)
			.map(stored -> new String(cipher.decrypt(
				new DataCipher.Encrypted(stored.getPhoneKeyVersion(), stored.getPhoneEnc()), purpose(userId)),
				StandardCharsets.UTF_8))
			.orElse(null);
		return new ProfileResponse(loginId, phone == null ? null : mask(phone));
	}

	@Override
	@Transactional
	public ProfileResponse changePhone(long userId, String loginId, String phone) {
		String digits = phone.replace("-", "");
		DataCipher.Encrypted encrypted = cipher.encrypt(digits.getBytes(StandardCharsets.UTF_8), purpose(userId));
		userRepository.updatePhone(userId, encrypted.data(), encrypted.keyVersion());
		auditService.recordSuccess("CHANGE_PHONE", "user=" + userId);
		log.info("연락처 변경: userId={}", userId);
		return new ProfileResponse(loginId, mask(digits));
	}

	/** 앞 3자리와 끝 4자리만 남긴다. 예: 01012345678 → 010-****-5678. */
	static String mask(String digits) {
		return digits.substring(0, 3) + "-" + "*".repeat(digits.length() - 7) + "-" + digits.substring(digits.length() - 4);
	}

	/** 암호문을 이 사용자의 연락처로만 쓰이게 묶는다. 키 교체 작업도 같은 값을 쓴다. */
	public static String purpose(long userId) {
		return "phone:" + userId;
	}
}
