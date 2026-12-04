package com.exchange.domain.user.dto;

import java.util.Collection;
import java.util.List;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import com.exchange.domain.user.entity.Role;
import com.exchange.domain.user.entity.User;

/** 세션에 저장하는 로그인 사용자. 인증이 끝나면 비밀번호 해시를 지운다. */
public final class LoginUser implements UserDetails, CredentialsContainer {

	private final Long userId;
	private final String loginId;
	private final Role role;
	private final boolean locked;
	private String passwordHash;

	// 엔티티에서 필요한 값만 옮긴다.
	private LoginUser(User user, boolean locked) {
		this.userId = user.getUserId();
		this.loginId = user.getLoginId();
		this.role = user.getRole();
		this.locked = locked;
		this.passwordHash = user.getPasswordHash();
	}

	// API 키로 인증한 사용자. 비밀번호가 없고 잠금은 세션 로그인에만 적용한다.
	private LoginUser(long userId, String loginId, Role role) {
		this.userId = userId;
		this.loginId = loginId;
		this.role = role;
		this.locked = false;
		this.passwordHash = null;
	}

	/** API 키로 인증한 요청의 사용자. 그 요청에만 쓰고 세션에 저장하지 않는다. */
	public static LoginUser forApiKey(long userId, String loginId, Role role) {
		return new LoginUser(userId, loginId, role);
	}

	/** 사용자 엔티티와 DB 시계로 판단한 잠금 여부로 만든다. */
	public static LoginUser of(User user, boolean locked) {
		return new LoginUser(user, locked);
	}

	/** 사용자 ID. */
	public Long userId() {
		return userId;
	}

	/** 역할. */
	public Role role() {
		return role;
	}

	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
	}

	@Override
	public String getPassword() {
		return passwordHash;
	}

	@Override
	public String getUsername() {
		return loginId;
	}

	@Override
	public boolean isAccountNonLocked() {
		return !locked;
	}

	@Override
	public void eraseCredentials() {
		passwordHash = null;
	}
}
