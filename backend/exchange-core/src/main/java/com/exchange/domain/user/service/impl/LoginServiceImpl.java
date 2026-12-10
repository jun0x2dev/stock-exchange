package com.exchange.domain.user.service.impl;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.domain.user.entity.User;
import com.exchange.domain.user.repository.UserRepository;
import com.exchange.domain.user.service.LoginService;
import com.exchange.global.error.ErrorCode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 로그인 실패가 이어지면 계정을 잠근다. */
@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LoginServiceImpl implements LoginService {

	private static final int MAX_FAILURES = 5;
	private static final int LOCK_MINUTES = 15;
	// 한 IP에서 여러 계정을 돌아가며 시도하면 계정 잠금으로는 막지 못한다. 이상거래 탐지가 경보하는 기준과 같다(프로젝트 정책).
	private static final int MAX_FAILURES_PER_IP = 20;
	private static final int IP_WINDOW_MINUTES = 10;

	private final UserRepository userRepository;
	private final AuditService auditService;

	@Override
	public UserDetails loadUserByUsername(String loginId) {
		return userRepository.findByLoginId(loginId)
			.map(user -> LoginUser.of(user, userRepository.isLocked(user.getUserId())))
			.orElseThrow(() -> new UsernameNotFoundException("사용자를 찾을 수 없습니다."));
	}

	@Override
	@Transactional
	public void onSuccess(LoginUser user) {
		userRepository.clearFailures(user.userId());
		auditService.recordLogin(user.userId(), true);
	}

	@Override
	@Transactional
	public boolean blockIfTooManyFailures(String ip) {
		// 막힌 시도는 실패로 세지 않으므로, 마지막 실패에서 10분이 지나면 풀린다.
		if (auditService.countLoginFailures(ip, IP_WINDOW_MINUTES) < MAX_FAILURES_PER_IP) {
			return false;
		}
		auditService.recordFailure("LOGIN", ErrorCode.LOGIN_RATE_LIMITED.name());
		// IP는 감사 로그에만 남긴다.
		log.warn("IP별 로그인 실패 제한으로 로그인을 막음");
		return true;
	}

	@Override
	@Transactional
	public void onFailure(String loginId, boolean alreadyLocked) {
		if (!alreadyLocked) {
			userRepository.recordFailure(loginId, MAX_FAILURES, LOCK_MINUTES);
		}
		// 입력한 아이디는 남기지 않는다. 아이디 칸에 비밀번호를 잘못 넣는 경우가 있다.
		Long userId = userRepository.findByLoginId(loginId).map(User::getUserId).orElse(null);
		auditService.recordLogin(userId, false);
		log.warn("로그인 실패: userId={}, locked={}", userId, alreadyLocked);
	}
}
