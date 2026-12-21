package com.exchange.domain.totp.service.impl;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.codec.binary.Base32;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.totp.dto.TotpEnrollment;
import com.exchange.domain.totp.dto.TotpStatus;
import com.exchange.domain.totp.exception.TotpException;
import com.exchange.domain.totp.repository.TotpRepository;
import com.exchange.domain.totp.service.TotpService;
import com.exchange.global.crypto.DataCipher;
import com.exchange.global.error.ErrorCode;

import lombok.extern.slf4j.Slf4j;

/**
 * TOTP 구현. 코드 계산은 RFC 6238 라이브러리(java-otp)에 맡긴다. 인증 앱 호환을 위해 HMAC-SHA1, 6자리, 30초다.
 *
 * <p>휴대폰과 서버의 시계 차이를 고려해 앞뒤 한 구간(±30초)까지 받는다. 시각은 DB 시계를 쓴다.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class TotpServiceImpl implements TotpService {

	private static final String ISSUER = "StockExchange-Mock";
	private static final Duration STEP = Duration.ofSeconds(30);
	private static final int SECRET_BYTES = 20;
	private static final int MAX_FAILURES = 5;
	private static final int LOCK_MINUTES = 15;
	private static final Pattern CODE = Pattern.compile("\\d{6}");
	private static final SecureRandom RANDOM = new SecureRandom();

	private final TotpRepository totpRepository;
	private final DataCipher cipher;
	private final AuditService auditService;
	private final TransactionTemplate separate;
	private final TimeBasedOneTimePasswordGenerator generator;

	/** 저장소, 암호화, 감사 로그와, 실패를 따로 기록할 트랜잭션 관리자를 받는다. */
	public TotpServiceImpl(TotpRepository totpRepository, DataCipher cipher, AuditService auditService,
			PlatformTransactionManager transactionManager) {
		this.totpRepository = totpRepository;
		this.cipher = cipher;
		this.auditService = auditService;
		this.separate = new TransactionTemplate(transactionManager);
		this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		try {
			this.generator = new TimeBasedOneTimePasswordGenerator(STEP, 6,
				TimeBasedOneTimePasswordGenerator.TOTP_ALGORITHM_HMAC_SHA1);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public TotpStatus status(long userId) {
		return new TotpStatus(totpRepository.find(userId).map(TotpRepository.Credential::getConfirmed).orElse(false));
	}

	@Override
	@Transactional
	public TotpEnrollment enroll(long userId, String loginId) {
		byte[] secret = new byte[SECRET_BYTES];
		RANDOM.nextBytes(secret);
		DataCipher.Encrypted encrypted = cipher.encrypt(secret, purpose(userId));
		totpRepository.startEnrollment(userId, encrypted.data(), encrypted.keyVersion())
			.orElseThrow(() -> new TotpException(ErrorCode.TOTP_ALREADY_ENROLLED));
		auditService.recordSuccess("TOTP_ENROLL", null);
		String base32 = new Base32().encodeToString(secret).replace("=", "");
		String label = URLEncoder.encode(ISSUER + ":" + loginId, StandardCharsets.UTF_8).replace("+", "%20");
		return new TotpEnrollment(base32, "otpauth://totp/" + label + "?secret=" + base32 + "&issuer=" + ISSUER
			+ "&algorithm=SHA1&digits=6&period=30");
	}

	@Override
	@Transactional
	public void confirm(long userId, String code) {
		TotpRepository.Credential credential = totpRepository.find(userId)
			.filter(c -> !c.getConfirmed()).orElseThrow(() -> new TotpException(ErrorCode.TOTP_NOT_ENROLLING));
		check(userId, credential, code, true);
		auditService.recordSuccess("TOTP_CONFIRM", null);
		log.info("2단계 인증 등록: userId={}", userId);
	}

	@Override
	@Transactional
	public void verify(long userId, String code) {
		if (code == null || !CODE.matcher(code).matches()) {
			throw new TotpException(ErrorCode.TOTP_REQUIRED);
		}
		TotpRepository.Credential credential = totpRepository.find(userId).filter(TotpRepository.Credential::getConfirmed)
			.orElseThrow(() -> new TotpException(ErrorCode.TOTP_NOT_ENROLLED));
		check(userId, credential, code, false);
	}

	// 코드가 맞는 시간 구간을 찾아 기록한다. 틀리면 실패를 따로 남기고, 이미 쓴 구간이면 거부한다.
	private void check(long userId, TotpRepository.Credential credential, String code, boolean confirming) {
		if (credential.getLocked()) {
			throw new TotpException(ErrorCode.TOTP_LOCKED);
		}
		SecretKey key = new SecretKeySpec(cipher.decrypt(
			new DataCipher.Encrypted(credential.getKeyVersion(), credential.getSecretEnc()), purpose(userId)), "HmacSHA1");
		OptionalLong step = matchingStep(key, code, totpRepository.now() / STEP.toSeconds());
		if (step.isEmpty()) {
			// 작업 트랜잭션은 롤백되므로 실패 횟수와 감사 기록은 따로 커밋한다.
			separate.executeWithoutResult(status -> totpRepository.recordFailure(userId, MAX_FAILURES, LOCK_MINUTES));
			auditService.recordFailure("TOTP", ErrorCode.TOTP_INVALID.name());
			throw new TotpException(ErrorCode.TOTP_INVALID);
		}
		if (totpRepository.accept(userId, step.getAsLong(), confirming) != 1) {
			auditService.recordFailure("TOTP", ErrorCode.TOTP_REUSED.name());
			throw new TotpException(ErrorCode.TOTP_REUSED);
		}
	}

	// 지금 구간을 먼저, 그다음 앞뒤 구간을 본다. 걸린 시간으로 코드를 알아낼 수 없도록 끝까지 비교한다.
	private OptionalLong matchingStep(SecretKey key, String code, long now) {
		OptionalLong found = OptionalLong.empty();
		for (long step : new long[] { now, now - 1, now + 1 }) {
			if (MessageDigest.isEqual(codeAt(key, step).getBytes(StandardCharsets.US_ASCII),
				code.getBytes(StandardCharsets.US_ASCII)) && found.isEmpty()) {
				found = OptionalLong.of(step);
			}
		}
		return found;
	}

	// 시간 구간의 6자리 코드.
	private String codeAt(SecretKey key, long step) {
		try {
			return String.format("%06d", generator.generateOneTimePassword(key, Instant.ofEpochSecond(step * STEP.toSeconds())));
		} catch (InvalidKeyException e) {
			throw new IllegalStateException(e);
		}
	}

	/** 암호문을 이 사용자의 TOTP 비밀값으로만 쓰이게 묶는다. 키 교체 작업도 같은 값을 쓴다. */
	public static String purpose(long userId) {
		return "totp:" + userId;
	}
}
